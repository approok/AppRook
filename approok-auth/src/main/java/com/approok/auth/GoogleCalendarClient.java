package com.approok.auth;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import com.approok.core.json.JsonObject;
import com.approok.core.utils.HttpResponseBodyLimits;
import com.approok.security.OAuthAccessTokens;

/** Google OAuth client and the primary-calendar event endpoint. */
final class GoogleCalendarClient implements AutoCloseable {
    private static final String SCOPE = "https://www.googleapis.com/auth/calendar.events.owned";
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final long MAX_RESPONSE_BYTES = 1024 * 1024;
    private final HttpClient http;
    private final String clientId;
    private final String clientSecret;
    private final URI redirectUri;
    private final URI authorize;
    private final URI token;
    private final URI revoke;
    private final URI events;

    GoogleCalendarClient(JsonObject config, boolean browserSession, Endpoints fixture) {
        if (browserSession && List.of("authorizationUri", "tokenUri", "revocationUri", "calendarEventsUri").stream()
                .anyMatch(config::containsKey)) {
            throw new IllegalArgumentException("Browser calendar connections require Google's provider endpoints");
        }
        clientId = OAuthAuthorizationServerApplication.required(config, "clientId");
        clientSecret = OAuthAuthorizationServerApplication.required(config, "clientSecret");
        redirectUri = OAuthAccessTokens.httpsUri(OAuthAuthorizationServerApplication.required(config, "redirectUri"));
        if (redirectUri.getRawQuery() != null) throw new IllegalArgumentException("Google redirectUri must not contain a query");
        var endpoints = fixture == null ? new Endpoints(
                endpoint(config, "authorizationUri", "https://accounts.google.com/o/oauth2/v2/auth"),
                endpoint(config, "tokenUri", "https://oauth2.googleapis.com/token"),
                endpoint(config, "revocationUri", "https://oauth2.googleapis.com/revoke"),
                endpoint(config, "calendarEventsUri", "https://www.googleapis.com/calendar/v3/calendars/primary/events")) : fixture;
        authorize = endpoints.authorize();
        token = endpoints.token();
        revoke = endpoints.revoke();
        events = endpoints.events();
        http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    URI redirectUri() {
        return redirectUri;
    }

    String clientId() {
        return clientId;
    }

    String authorizationUrl(String state, String challenge, String nonce, String googleSubject) {
        var parameters = new HashMap<>(Map.of("response_type", "code", "client_id", clientId,
                "redirect_uri", redirectUri.toString(), "scope", nonce == null ? SCOPE : "openid " + SCOPE, "state", state,
                "code_challenge", challenge, "code_challenge_method", "S256",
                "access_type", "offline", "prompt", "consent select_account"));
        if (nonce != null) {
            parameters.put("nonce", nonce);
            parameters.put("login_hint", googleSubject);
        }
        return authorize + "?" + form(parameters);
    }

    CompletableFuture<Grant> exchange(String code, String verifier, boolean includeIdentity) {
        return requestForm(token, Map.of("grant_type", "authorization_code", "client_id", clientId,
                "client_secret", clientSecret, "redirect_uri", redirectUri.toString(),
                "code", code, "code_verifier", verifier)).thenApply(response -> {
                    var body = json(response);
                    return new Grant(tokens(response.statusCode(), body, null), includeIdentity ? body.getString("id_token") : null);
                });
    }

    CompletableFuture<OAuthConnectionStore.Tokens> refresh(String refreshToken) {
        return requestForm(token, Map.of("grant_type", "refresh_token", "client_id", clientId,
                "client_secret", clientSecret, "refresh_token", refreshToken))
                .thenApply(response -> tokens(response.statusCode(), json(response), refreshToken));
    }

    CompletableFuture<Boolean> revoke(String refreshToken) {
        return requestForm(revoke, Map.of("token", refreshToken))
                .thenApply(response -> response.statusCode() == 200 || response.statusCode() == 400
                        && "invalid_token".equals(json(response).getString("error")))
                .exceptionally(failure -> false);
    }

    CompletableFuture<JsonObject> createEvent(String access, JsonObject event) {
        var request = HttpRequest.newBuilder(events).timeout(TIMEOUT)
                .header("Authorization", "Bearer " + access).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(event.encode())).build();
        return send(request).thenApply(response -> {
            if (response.statusCode() != 200 && response.statusCode() != 201) {
                throw new ProviderFailure(response.statusCode(), false);
            }
            var result = json(response);
            String id = result.getString("id");
            if (id == null || id.isBlank()) throw new ProviderFailure(502, false);
            return new JsonObject().put("id", id).put("htmlLink", result.getString("htmlLink"));
        });
    }

    private CompletableFuture<HttpResponse<String>> requestForm(URI uri, Map<String, String> values) {
        return send(HttpRequest.newBuilder(uri).timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form(values))).build());
    }

    private CompletableFuture<HttpResponse<String>> send(HttpRequest request) {
        return http.sendAsync(request, HttpResponseBodyLimits.limiting(
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), MAX_RESPONSE_BYTES))
                .exceptionally(failure -> {
                    throw new ProviderFailure(502, false);
                });
    }

    private static OAuthConnectionStore.Tokens tokens(int status, JsonObject body, String backupRefreshToken) {
        if (status != 200) {
            throw new ProviderFailure(status, "invalid_grant".equals(body.getString("error")));
        }
        String access = body.getString("access_token");
        String refresh = body.getString("refresh_token");
        if (refresh == null) refresh = backupRefreshToken;
        Object duration = body.getValue("expires_in");
        if (access == null || !access.matches("[A-Za-z0-9._~+/=-]+")
                || refresh == null || refresh.isBlank() || !"Bearer".equalsIgnoreCase(body.getString("token_type"))
                || !(duration instanceof Number seconds) || seconds.longValue() < 1 || seconds.longValue() > 604800) {
            throw new ProviderFailure(502, false);
        }
        String scope = body.getString("scope");
        if (scope != null && !Arrays.asList(scope.split(" +")).contains(SCOPE)) {
            throw new ProviderFailure(403, false);
        }
        return new OAuthConnectionStore.Tokens(access, refresh, System.currentTimeMillis() + seconds.longValue() * 1000);
    }

    private static JsonObject json(HttpResponse<String> response) {
        try {
            return new JsonObject(response.body());
        } catch (RuntimeException invalid) {
            throw new ProviderFailure(response.statusCode(), false);
        }
    }

    private static URI endpoint(JsonObject config, String field, String defaultValue) {
        URI uri = OAuthAccessTokens.httpsUri(config.getString(field, defaultValue));
        if (uri.getRawQuery() != null) throw new IllegalArgumentException("Google endpoint must not contain a query");
        return uri;
    }

    static String form(Map<String, String> values) {
        return values.entrySet().stream().map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
    }

    @Override
    public void close() {
        http.shutdownNow();
    }

    /**
     * Holds the discovered endpoints needed for Google Calendar access.
     */
    record Endpoints(URI authorize, URI token, URI revoke, URI events) {}

    /**
     * Holds the token response from an authorization or refresh request.
     */
    record Grant(OAuthConnectionStore.Tokens tokens, String idToken) {
        @Override public String toString() { return "Google Calendar grant"; }
    }

    /**
     * Reports a failure from the Google Calendar or OAuth endpoint.
     */
    static final class ProviderFailure extends RuntimeException {
        final int status;
        final boolean invalidGrant;

        ProviderFailure(int status, boolean invalidGrant) {
            super("Google Calendar request failed");
            this.status = status;
            this.invalidGrant = invalidGrant;
        }
    }
}
