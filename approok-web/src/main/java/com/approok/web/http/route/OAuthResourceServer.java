package com.approok.web.http.route;

import static io.netty.handler.codec.http.HttpHeaderNames.AUTHORIZATION;
import static io.netty.handler.codec.http.HttpHeaderNames.WWW_AUTHENTICATE;
import static io.netty.handler.codec.http.HttpResponseStatus.FORBIDDEN;
import static io.netty.handler.codec.http.HttpResponseStatus.INTERNAL_SERVER_ERROR;
import static io.netty.handler.codec.http.HttpResponseStatus.SERVICE_UNAVAILABLE;
import static io.netty.handler.codec.http.HttpResponseStatus.UNAUTHORIZED;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.GeneralSecurityException;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.regex.Pattern;

import com.approok.core.json.JsonObject;
import com.approok.security.OAuthAccessTokens;
import com.approok.web.HttpUtil;
import com.approok.web.config.OAuthResourceServerConfig;
import com.approok.web.http.HttpRoutingContext;
import com.auth0.jwt.interfaces.DecodedJWT;

/** REST authorization policy and its issuer-scoped public-key cache. */
final class OAuthResourceServer implements AutoCloseable {
    private static final Pattern BEARER = Pattern.compile("(?i:Bearer) +([A-Za-z0-9_.-]+)");
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private static final long CACHE_NANOS = Duration.ofMinutes(5).toNanos();
    private static final long RETRY_NANOS = Duration.ofSeconds(5).toNanos();

    private final Map<Route, Set<String>> rules;
    private final String issuer;
    private final String audience;
    private final URI metadataUri;
    private final URI configuredJwks;
    private final HttpClient client;
    private Map<String, RSAPublicKey> keys = Map.of();
    private long expiresAt;
    private long nextRefresh;
    private boolean hasAttemptedRefresh;
    private CompletableFuture<Map<String, RSAPublicKey>> loading;

    OAuthResourceServer(OAuthResourceServerConfig config) {
        URI issuerUri = OAuthAccessTokens.issuer(config.issuer());
        issuer = config.issuer();
        if (config.audience() == null || config.audience().isBlank()) {
            throw new IllegalArgumentException("OAuth resource server audience is required");
        }
        audience = config.audience();
        metadataUri = issuerUri.resolve("/.well-known/oauth-authorization-server" + issuerUri.getRawPath());
        configuredJwks = config.jwksUri() == null ? null : OAuthAccessTokens.httpsUri(config.jwksUri());
        if (config.defaultPolicy() != null && !"deny".equals(config.defaultPolicy())) {
            throw new IllegalArgumentException("OAuth resource server defaultPolicy must be deny");
        }
        if (config.routes() == null || config.routes().isEmpty()) {
            throw new IllegalArgumentException("OAuth resource server routes are required");
        }
        Map<Route, Set<String>> configured = new HashMap<>();
        for (var rule : config.routes()) {
            if (rule.method() == null || !rule.method().matches("[A-Za-z]+")
                    || rule.path() == null || !rule.path().startsWith("/") || rule.path().contains("?")
                    || rule.scopes() == null || rule.scopes().isEmpty()) {
                throw new IllegalArgumentException("OAuth route requires a method, path and scopes");
            }
            var route = new Route(rule.method().toUpperCase(Locale.ROOT), HttpRouteMatcher.path(rule.path()));
            var scopes = Set.copyOf(rule.scopes().stream().map(OAuthAccessTokens::scope).toList());
            if (configured.putIfAbsent(route, scopes) != null) {
                throw new IllegalArgumentException("Duplicate OAuth authorization rule for " + route);
            }
        }
        rules = Map.copyOf(configured);
        client = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER)
                .version(HttpClient.Version.HTTP_1_1).build();
    }

    void authorize(HttpRoutingContext context, Runnable dispatch) {
        var request = context.request();
        Set<String> required = rules.get(new Route(request.method().name(), HttpRouteMatcher.path(request.uri())));
        if (required == null) {
            HttpUtil.endResponse(context.response(), FORBIDDEN);
            return;
        }
        var headers = request.headers().getAll(AUTHORIZATION);
        if (headers.isEmpty()) {
            rejectToken(context, null);
            return;
        }
        var bearer = BEARER.matcher(headers.getFirst());
        if (headers.size() != 1 || !bearer.matches()) {
            rejectToken(context, "invalid_token");
            return;
        }
        DecodedJWT jwt;
        try {
            jwt = OAuthAccessTokens.decode(bearer.group(1));
        } catch (RuntimeException invalid) {
            rejectToken(context, "invalid_token");
            return;
        }
        var channel = context.response().getChannelContext().channel();
        key(jwt.getKeyId()).whenComplete((key, failure) -> channel.eventLoop().execute(() -> {
            if (!channel.isActive()) return;
            if (failure != null) {
                HttpUtil.endResponse(context.response(), SERVICE_UNAVAILABLE);
                return;
            }
            OAuthAccessTokens.Principal principal;
            boolean userDelegated = false;
            boolean clientCredentials = false;
            try {
                principal = key == null ? null : OAuthAccessTokens.verify(jwt, key, issuer, audience);
                userDelegated = principal != null && OAuthAccessTokens.isUserDelegated(jwt);
                clientCredentials = principal != null && OAuthAccessTokens.isClientCredentials(jwt)
                        && principal.clientId().equals(principal.subject());
            } catch (RuntimeException invalid) {
                principal = null;
            }
            if (principal == null) {
                rejectToken(context, "invalid_token");
            } else if (!principal.scopes().containsAll(required)) {
                context.response().headers().set(WWW_AUTHENTICATE, "Bearer error=\"insufficient_scope\"");
                HttpUtil.endResponse(context.response(), FORBIDDEN, new JsonObject().put("error", "insufficient_scope"));
            } else {
                context.data().put("oauthPrincipal", principal);
                if (userDelegated) context.data().put("oauthUserSubject", principal.subject());
                if (clientCredentials) context.data().put("oauthClientCredentialsId", principal.clientId());
                try {
                    dispatch.run();
                } catch (Exception handlerFailure) {
                    HttpUtil.endResponse(context.response(), INTERNAL_SERVER_ERROR);
                }
            }
        }));
    }

    private static void rejectToken(HttpRoutingContext context, String error) {
        context.response().headers().set(WWW_AUTHENTICATE, error == null ? "Bearer" : "Bearer error=\"" + error + "\"");
        if (error == null) HttpUtil.endResponse(context.response(), UNAUTHORIZED);
        else HttpUtil.endResponse(context.response(), UNAUTHORIZED, new JsonObject().put("error", error));
    }

    private synchronized CompletableFuture<RSAPublicKey> key(String kid) {
        long now = System.nanoTime();
        boolean fresh = !keys.isEmpty() && now - expiresAt < 0;
        if (fresh && keys.containsKey(kid)) return CompletableFuture.completedFuture(keys.get(kid));
        if (loading != null) return loading.thenApply(found -> found.get(kid));
        if (hasAttemptedRefresh && now - nextRefresh < 0) {
            return fresh ? CompletableFuture.completedFuture(null)
                    : CompletableFuture.failedFuture(new IOException("OAuth keys unavailable"));
        }

        hasAttemptedRefresh = true;
        nextRefresh = now + RETRY_NANOS;
        CompletableFuture<Map<String, RSAPublicKey>> pending = loadKeys();
        loading = pending;
        pending.whenComplete((found, failure) -> {
            synchronized (this) {
                if (failure == null) {
                    keys = found;
                    expiresAt = System.nanoTime() + CACHE_NANOS;
                }
                loading = null;
            }
        });
        return pending.thenApply(found -> found.get(kid));
    }

    private CompletableFuture<Map<String, RSAPublicKey>> loadKeys() {
        CompletableFuture<URI> jwks = configuredJwks != null
                ? CompletableFuture.completedFuture(configuredJwks)
                : getJson(metadataUri).thenApply(metadata -> {
                    if (!issuer.equals(metadata.getString("issuer"))) {
                        throw new IllegalArgumentException("OAuth metadata issuer does not match");
                    }
                    return OAuthAccessTokens.httpsUri(metadata.getString("jwks_uri"));
                });
        return jwks.thenCompose(this::getJson).thenApply(document -> {
            var entries = document.getJsonArray("keys");
            if (entries == null) throw new IllegalArgumentException("OAuth JWKS has no keys");
            Map<String, RSAPublicKey> keys = new HashMap<>();
            for (var entry : entries.streamAsJsonObject().toList()) {
                String kid = entry.getString("kid");
                String use = entry.getString("use");
                String alg = entry.getString("alg");
                if (kid == null || kid.isBlank() || !"RSA".equals(entry.getString("kty"))
                        || (use != null && !"sig".equals(use)) || (alg != null && !"RS256".equals(alg))) continue;
                var operations = entry.getJsonArray("key_ops");
                if (operations != null && operations.stream().noneMatch("verify"::equals)) continue;
                try {
                    if (keys.putIfAbsent(kid, OAuthAccessTokens.readPublicJwk(entry)) != null) {
                        throw new IllegalArgumentException("Duplicate OAuth key identifier");
                    }
                } catch (GeneralSecurityException failure) {
                    throw new CompletionException(failure);
                }
            }
            if (keys.isEmpty()) throw new IllegalArgumentException("OAuth JWKS has no usable verification keys");
            return Map.copyOf(keys);
        });
    }

    private CompletableFuture<JsonObject> getJson(URI uri) {
        var request = HttpRequest.newBuilder(uri).timeout(TIMEOUT).header("Accept", "application/json").build();
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).thenApply(response -> {
            if (response.statusCode() != 200 || response.body().length() > 256 * 1024) {
                throw new IllegalArgumentException("Invalid OAuth discovery or key response");
            }
            return new JsonObject(response.body());
        });
    }

    @Override
    public void close() {
        client.shutdownNow();
    }

    /**
     * Keys the OAuth policy by HTTP method and route path.
     */
    private record Route(String method, String path) {
    }
}
