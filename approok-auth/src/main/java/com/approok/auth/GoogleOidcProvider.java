package com.approok.auth;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;

import com.approok.core.json.JsonObject;
import com.approok.core.utils.HttpResponseBodyLimits;
import com.approok.security.OAuthAccessTokens;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.interfaces.DecodedJWT;

/** Exchanges an OIDC code and validates the identity asserted by Google's signing keys. */
final class GoogleOidcProvider implements AutoCloseable {
    private static final String ISSUER = "https://accounts.google.com";
    private static final String LEGACY_ISSUER = "accounts.google.com";
    static final URI GOOGLE_DISCOVERY = URI.create(ISSUER + "/.well-known/openid-configuration");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final long KEY_RETRY = Duration.ofSeconds(10).toNanos();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();

    private final String clientId;
    private final String clientSecret;
    private final URI redirectUri;
    private final URI discoveryUri;
    private final HttpClient http;
    private CompletableFuture<Endpoints> discovery;
    private long discoveryExpiry;
    private KeySet cachedKeys;
    private URI loadingJwks;
    private CompletableFuture<KeySet> loadingKeys;
    private URI probedJwks;
    private long probeKeysAt;

    GoogleOidcProvider(JsonObject config, URI discoveryUri) {
        if (config.containsKey("discoveryUri")) throw new IllegalArgumentException("Google OIDC discovery URI is fixed");
        this.clientId = OAuthAuthorizationServerApplication.required(config, "clientId");
        this.clientSecret = OAuthAuthorizationServerApplication.required(config, "clientSecret");
        this.redirectUri = endpoint(OAuthAuthorizationServerApplication.required(config, "redirectUri"));
        this.discoveryUri = endpoint(discoveryUri.toString());
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    URI redirectUri() { return redirectUri; }

    synchronized CompletableFuture<Endpoints> endpoints() {
        if (discovery != null && (!discovery.isDone() || System.nanoTime() - discoveryExpiry < 0)) return discovery;
        var request = get(discoveryUri).thenApply(response -> {
            JsonObject document = json(response);
            if (!ISSUER.equals(document.getString("issuer"))) throw new ProviderUnavailable();
            return new Endpoints(endpoint(document.getString("authorization_endpoint")),
                    endpoint(document.getString("token_endpoint")), endpoint(document.getString("jwks_uri")), expiry(response));
        });
        discovery = request;
        request.whenComplete((result, failure) -> {
            synchronized (this) {
                if (discovery == request) discoveryExpiry = result == null ? System.nanoTime() : result.expiresAt();
            }
        });
        return request;
    }

    String authorizationUrl(Endpoints endpoints, String state, String nonce, String challenge) {
        return endpoints.authorize() + "?" + GoogleCalendarClient.form(Map.of("client_id", clientId,
                "scope", "openid", "response_type", "code", "redirect_uri", redirectUri.toString(),
                "state", state, "nonce", nonce, "code_challenge", challenge, "code_challenge_method", "S256",
                "prompt", "select_account"));
    }

    CompletableFuture<String> subject(Endpoints endpoints, String code, String verifier, String nonce) {
        String form = GoogleCalendarClient.form(Map.of("grant_type", "authorization_code", "code", code,
                "code_verifier", verifier, "redirect_uri", redirectUri.toString(),
                "client_id", clientId, "client_secret", clientSecret));
        var request = HttpRequest.newBuilder(endpoints.token()).timeout(TIMEOUT)
                .header("Content-Type", "application/x-www-form-urlencoded").header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        return send(request).thenCompose(response -> {
            if (response.statusCode() == 400 || response.statusCode() == 401) throw new InvalidIdentity();
            JsonObject token = json(response);
            return verifyIdentity(endpoints, token.getString("id_token"), token.getString("access_token"), nonce, clientId);
        });
    }

    CompletableFuture<String> verifyIdentity(String idToken, String accessToken, String nonce, String audience) {
        return endpoints().thenCompose(endpoints -> verifyIdentity(endpoints, idToken, accessToken, nonce, audience));
    }

    private CompletableFuture<String> verifyIdentity(Endpoints endpoints, String idToken, String accessToken, String nonce,
            String audience) {
        DecodedJWT jwt = decode(idToken);
        return key(endpoints.jwks(), jwt.getKeyId()).thenApply(key -> verify(jwt, key, nonce, accessToken, audience));
    }

    static boolean googleIssuer(String issuer) { return ISSUER.equals(issuer) || LEGACY_ISSUER.equals(issuer); }

    private static DecodedJWT decode(String token) {
        if (token == null || token.length() > 16_384) throw new InvalidIdentity();
        try {
            DecodedJWT jwt = JWT.decode(token);
            if (!"RS256".equals(jwt.getAlgorithm()) || jwt.getKeyId() == null || jwt.getKeyId().isBlank()
                    || jwt.getKeyId().length() > 128 || (jwt.getType() != null && !"JWT".equalsIgnoreCase(jwt.getType()))
                    || !jwt.getHeaderClaim("crit").isNull()) throw new InvalidIdentity();
            return jwt;
        } catch (JWTVerificationException invalid) {
            throw new InvalidIdentity();
        }
    }

    private static String verify(DecodedJWT jwt, RSAPublicKey key, String nonce, String accessToken, String audience) {
        if (key == null) throw new InvalidIdentity();
        try {
            var verified = JWT.require(Algorithm.RSA256(key, null)).withIssuer(ISSUER, LEGACY_ISSUER)
                    .withAudience(audience).withClaim("nonce", nonce).acceptLeeway(30).build().verify(jwt.getToken());
            String subject = verified.getSubject();
            var party = verified.getClaim("azp");
            var accessHash = verified.getClaim("at_hash");
            if (!List.of(audience).equals(verified.getAudience()) || (!party.isNull() && !audience.equals(party.asString()))
                    || verified.getExpiresAt() == null || verified.getIssuedAt() == null
                    || !verified.getExpiresAt().after(verified.getIssuedAt())
                    || !verified.getExpiresAt().toInstant().isAfter(Instant.now())
                    || !validSubject(subject) || (!accessHash.isNull() && !matchesAccessHash(accessHash.asString(), accessToken))) {
                throw new InvalidIdentity();
            }
            return subject;
        } catch (JWTVerificationException | GeneralSecurityException invalid) {
            throw new InvalidIdentity();
        }
    }

    static boolean validSubject(String subject) {
        return subject != null && subject.matches("[!-~]{1,255}");
    }

    private static boolean matchesAccessHash(String hash, String accessToken) throws GeneralSecurityException {
        if (hash == null || accessToken == null || !accessToken.matches("[!-~]+")) return false;
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(accessToken.getBytes(StandardCharsets.US_ASCII));
        return MessageDigest.isEqual(hash.getBytes(StandardCharsets.US_ASCII),
                URL_ENCODER.encode(Arrays.copyOf(digest, digest.length / 2)));
    }

    private synchronized CompletableFuture<RSAPublicKey> key(URI uri, String kid) {
        long now = System.nanoTime();
        boolean fresh = cachedKeys != null && cachedKeys.uri().equals(uri) && now - cachedKeys.expiresAt() < 0;
        if (fresh) {
            var key = cachedKeys.keys().get(kid);
            if (key != null) return CompletableFuture.completedFuture(key);
        }
        if (loadingKeys != null && loadingJwks.equals(uri)) return loadingKeys.thenApply(set -> set.keys().get(kid));
        if (fresh) {
            if (uri.equals(probedJwks) && now - probeKeysAt < 0) return CompletableFuture.completedFuture(null);
            probedJwks = uri;
            probeKeysAt = now + KEY_RETRY;
        }

        loadingJwks = uri;
        var request = get(uri).thenApply(response -> readKeys(uri, response));
        loadingKeys = request;
        request.whenComplete((result, failure) -> {
            synchronized (this) {
                if (loadingKeys == request) {
                    if (result != null) cachedKeys = result;
                    loadingKeys = null;
                }
            }
        });
        return request.thenApply(set -> set.keys().get(kid));
    }

    private static KeySet readKeys(URI uri, HttpResponse<String> response) {
        var entries = json(response).getJsonArray("keys");
        if (entries == null || entries.size() > 64) throw new ProviderUnavailable();
        var keys = new HashMap<String, RSAPublicKey>();
        try {
            for (var entry : entries.streamAsJsonObject().toList()) {
                String kid = entry.getString("kid");
                var operations = entry.getJsonArray("key_ops");
                if (kid == null || kid.isBlank() || kid.length() > 128 || !"RSA".equals(entry.getString("kty"))
                        || !"sig".equals(entry.getString("use", "sig")) || !"RS256".equals(entry.getString("alg", "RS256"))
                        || (operations != null && operations.stream().noneMatch("verify"::equals))) continue;
                if (keys.putIfAbsent(kid, OAuthAccessTokens.readPublicJwk(entry)) != null) throw new ProviderUnavailable();
            }
        } catch (GeneralSecurityException invalid) {
            throw new ProviderUnavailable();
        }
        if (keys.isEmpty()) throw new ProviderUnavailable();
        return new KeySet(uri, Map.copyOf(keys), expiry(response));
    }

    private static long expiry(HttpResponse<?> response) {
        long seconds = 300;
        for (String header : response.headers().allValues("Cache-Control")) {
            for (String directive : header.split(",")) {
                String value = directive.trim().toLowerCase(java.util.Locale.ROOT);
                if (value.equals("no-store") || value.equals("no-cache")) return System.nanoTime();
                if (value.startsWith("max-age=")) {
                    try {
                        seconds = Math.clamp(Long.parseLong(value.substring(8)), 0, 3600);
                    } catch (NumberFormatException invalid) {
                        return System.nanoTime();
                    }
                }
            }
        }
        return System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
    }

    private CompletableFuture<HttpResponse<String>> get(URI uri) {
        return send(HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", "application/json").GET().build());
    }

    private CompletableFuture<HttpResponse<String>> send(HttpRequest request) {
        var response = http.sendAsync(request, HttpResponseBodyLimits.limiting(
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8), 256 * 1024));
        return response.copy().orTimeout(TIMEOUT.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .whenComplete((ignored, failure) -> {
                    if (failure instanceof TimeoutException) response.cancel(true);
                });
    }

    private static JsonObject json(HttpResponse<String> response) {
        if (response.statusCode() != 200) throw new ProviderUnavailable();
        return new JsonObject(response.body());
    }

    private static URI endpoint(String value) {
        URI uri = OAuthAccessTokens.httpsUri(value);
        if (uri.getRawQuery() != null) throw new IllegalArgumentException("OIDC URLs must not contain a query");
        return uri;
    }

    @Override public void close() { http.shutdownNow(); }

    /**
     * Stores the endpoints used for discovery and token validation.
     */
    record Endpoints(URI authorize, URI token, URI jwks, long expiresAt) {}
    /**
     * Stores the provider keys available for identity verification.
     */
    private record KeySet(URI uri, Map<String, RSAPublicKey> keys, long expiresAt) {}
    /**
     * Signals that a provider response cannot establish a valid identity.
     */
    static final class InvalidIdentity extends RuntimeException {}
    /**
     * Signals that the provider could not complete an identity request.
     */
    private static final class ProviderUnavailable extends RuntimeException {}
}
