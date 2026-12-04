package com.approok.auth;

import static io.netty.handler.codec.http.HttpResponseStatus.BAD_GATEWAY;
import static io.netty.handler.codec.http.HttpResponseStatus.BAD_REQUEST;
import static io.netty.handler.codec.http.HttpResponseStatus.CONFLICT;
import static io.netty.handler.codec.http.HttpResponseStatus.CREATED;
import static io.netty.handler.codec.http.HttpResponseStatus.FORBIDDEN;
import static io.netty.handler.codec.http.HttpResponseStatus.NO_CONTENT;
import static io.netty.handler.codec.http.HttpResponseStatus.OK;
import static io.netty.handler.codec.http.HttpResponseStatus.SEE_OTHER;
import static io.netty.handler.codec.http.HttpResponseStatus.SERVICE_UNAVAILABLE;
import static io.netty.handler.codec.http.HttpResponseStatus.UNAUTHORIZED;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.route.HttpRouteMatcher;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Owns browser handshakes and provider credentials for one application. */
final class OAuthCalendarConnections {
    static final String ROOT = "/oauth/connections/google-calendar";
    private static final String AUTHORIZE = ROOT + "/authorize";
    private static final String CALLBACK = ROOT + "/callback";
    private static final String EVENTS = ROOT + "/events";
    private static final String STATUS = ROOT + "/status";
    private static final String COOKIE = "__Host-approok-google-calendar";
    private static final Duration HANDSHAKE_TIME = Duration.ofMinutes(5);
    private static final long REFRESH_MARGIN = Duration.ofSeconds(30).toMillis();
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    // All connection state and file operations stay on one AppRook worker.
    private final Executor worker;
    private final String issuer;
    private final GoogleCalendarClient google;
    private final GoogleOidcLogin oidcLogin;
    private final String returnPath;
    private final OAuthConnectionStore store;
    private final Map<String, Pending> pending = new HashMap<>();
    private final Map<String, CompletableFuture<OAuthConnectionStore.Tokens>> refreshing = new HashMap<>();
    private final Set<String> disconnecting = new HashSet<>();
    private boolean closed;

    OAuthCalendarConnections(RestAPIApplication application, JsonObject config, Executor worker,
            GoogleOidcLogin oidcLogin, GoogleCalendarClient.Endpoints fixture) throws IOException {
        var endpoint = application.getEndPointConfig();
        issuer = requireIssuer(endpoint);
        JsonObject googleConfig = config.getJsonObject("googleCalendar");
        if (googleConfig == null) throw new IllegalArgumentException("oauthConnections.googleCalendar is required");
        this.worker = worker;
        this.oidcLogin = oidcLogin;
        returnPath = config.getString("returnPath");
        if (returnPath != null && oidcLogin == null) throw new IllegalArgumentException("Calendar returnPath requires browserSession");
        google = new GoogleCalendarClient(googleConfig, oidcLogin != null, fixture);
        try {
            validateCallbackPath(endpoint);
            var namespace = new JsonArray().add(application.name()).add(issuer).add(google.clientId());
            if (oidcLogin != null) namespace.add("browserSession");
            store = new OAuthConnectionStore(Path.of(OAuthAuthorizationServerApplication.required(config, "storageFile")),
                    OAuthAuthorizationServerApplication.required(config, "storageKey"), namespace.encode());
        } catch (IOException | RuntimeException failure) {
            google.close();
            throw failure;
        }
    }

    void validateEndpoint(HttpServerConfig endpoint) {
        if (!issuer.equals(requireIssuer(endpoint))) {
            throw new IllegalArgumentException("The OAuth connection store is bound to the original issuer");
        }
        validateCallbackPath(endpoint);
    }

    private static String requireIssuer(HttpServerConfig endpoint) {
        var resource = endpoint.getHttpSecurityConfig().getOauthResourceServer();
        if (!endpoint.isSsl() || resource == null) {
            throw new IllegalArgumentException("OAuth connections require an HTTPS REST endpoint with OAuth resource security");
        }
        return resource.issuer();
    }

    private void validateCallbackPath(HttpServerConfig endpoint) {
        BrowserReturn.path(endpoint, returnPath);
        String root = HttpRouteMatcher.path(endpoint.getRootPath());
        String prefix = "/".equals(root) ? "" : root;
        if (!(prefix + CALLBACK).equals(google.redirectUri().getRawPath())) {
            throw new IllegalArgumentException("Google redirectUri must match the configured REST callback path");
        }
        if (oidcLogin != null) {
            if (!oidcLogin.matchesOrigin(google.redirectUri())) {
                throw new IllegalArgumentException("Calendar and OIDC callbacks must share a browser origin");
            }
            var rules = endpoint.getHttpSecurityConfig().getOauthResourceServer().routes();
            if (rules != null && rules.stream().anyMatch(rule -> {
                String path = HttpRouteMatcher.path(rule.path());
                return ("POST".equalsIgnoreCase(rule.method()) && (path.equals(prefix + AUTHORIZE) || path.equals(prefix + EVENTS)))
                        || ("DELETE".equalsIgnoreCase(rule.method()) && path.equals(prefix + ROOT))
                        || (returnPath != null && "GET".equalsIgnoreCase(rule.method()) && path.equals(prefix + STATUS));
            })) {
                throw new IllegalArgumentException("Browser calendar endpoints cannot also have bearer scope rules");
            }
        }
    }

    void register(RestAPIApplication app) {
        var router = app.getRouter();
        if (oidcLogin == null) {
            router.route(HttpMethod.POST, AUTHORIZE).handler(this::authorize);
            router.route(HttpMethod.POST, EVENTS).handler(this::create);
            router.route(HttpMethod.DELETE, ROOT).handler(this::disconnect);
        } else {
            router.browserAuthenticationRoute(HttpMethod.POST, AUTHORIZE, this::authorize);
            router.browserAuthenticationRoute(HttpMethod.POST, EVENTS, this::create);
            router.browserAuthenticationRoute(HttpMethod.DELETE, ROOT, this::disconnect);
            if (returnPath != null) router.browserAuthenticationGet(STATUS, this::status);
        }
        String browserReturn = BrowserReturn.path(app.getEndPointConfig(), returnPath);
        router.oauthCallback(CALLBACK, context -> callback(context, browserReturn));
    }

    private void status(HttpRoutingContext context) {
        Owner owner = owner(context, false);
        if (owner == null) return;
        reply(context, work(() -> {
            String key = owner.key();
            String state = disconnecting.contains(key) ? "disconnecting" : store.revocationPending(key) ? "revocation_pending"
                    : store.get(key) == null ? "disconnected" : "connected";
            return new Reply(OK, new JsonObject().put("status", state), null);
        }));
    }

    private void authorize(HttpRoutingContext context) {
        Owner owner = owner(context);
        if (owner == null) return;
        String key = owner.key();
        String browser = cookie(context);
        String binding = browser == null ? randomValue() : browser;
        reply(context, work(() -> {
            requireAvailable(key);
            requireNoExchange(key);
            if (store.revocationPending(key)) throw new Failure(CONFLICT, "revocation_pending");
            if (store.get(key) != null) throw new Failure(CONFLICT, "connection_already_exists");
            pending.values().removeIf(p -> !p.inFlight && (p.expired() || key.equals(p.owner.key())));
            if (pending.size() >= 1024) throw new Failure(SERVICE_UNAVAILABLE, "connection_capacity_reached");
            String state = randomValue();
            String verifier = randomValue();
            String nonce = owner.session() == null ? null : randomValue();
            String subject = owner.session() == null ? null : owner.session().googleSubject();
            pending.put(state, new Pending(owner, binding, verifier, nonce));
            return new Reply(OK, new JsonObject().put("authorizationUrl", google.authorizationUrl(state, challenge(verifier), nonce, subject)),
                    COOKIE + "=" + binding + "; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=300");
        }));
    }

    private void callback(HttpRoutingContext context, String browserReturn) {
        Map<String, String> parameters;
        try {
            parameters = OAuthAuthorizationServerApplication.form(URI.create(context.request().uri()).getRawQuery());
        } catch (IllegalArgumentException invalid) {
            reply(context, CompletableFuture.failedFuture(new Failure(BAD_REQUEST, "invalid_authorization")), browserReturn);
            return;
        }
        String state = parameters.get("state");
        var browser = cookie(context);
        var session = oidcLogin == null ? null : oidcLogin.identity(context);
        String code = parameters.get("code");
        reply(context, work(() -> {
            Pending flow = pending.get(state);
            if (flow == null || flow.expired() || flow.inFlight || !flow.browser.equals(browser)
                    || !Objects.equals(flow.owner.session(), session)) {
                throw new Failure(BAD_REQUEST, "invalid_authorization_state");
            }
            if (parameters.containsKey("error") || code == null || code.isBlank()) {
                pending.remove(state);
                throw new Failure(BAD_REQUEST, "authorization_not_granted");
            }
            flow.inFlight = true;
            return flow;
        }).thenCompose(flow -> CompletableFuture.completedFuture(code).thenCompose(value -> verifiedGrant(value, flow))
                .handleAsync((tokens, error) -> saveGrant(state, flow, tokens, error), worker)), browserReturn);
    }

    private Reply saveGrant(String state, Pending flow, OAuthConnectionStore.Tokens tokens, Throwable error) {
        checkOpen();
        if (!pending.remove(state, flow)) throw new Failure(CONFLICT, "authorization_expired");
        if (error != null) throw new CompletionException(error);
        if (flow.owner.session() != null && !oidcLogin.active(flow.owner.session())) {
            throw new Failure(UNAUTHORIZED, "session_required");
        }
        try {
            store.put(flow.owner.key(), tokens);
        } catch (IOException failure) {
            throw new CompletionException(failure);
        }
        return new Reply(OK, new JsonObject().put("status", "connected"), null);
    }

    private CompletableFuture<OAuthConnectionStore.Tokens> verifiedGrant(String code, Pending flow) {
        var session = flow.owner.session();
        return google.exchange(code, flow.verifier, session != null).thenCompose(grant -> {
            if (session == null) return CompletableFuture.completedFuture(grant.tokens());
            return oidcLogin.verifyIdentity(grant.idToken(), grant.tokens().access(), flow.nonce, google.clientId())
                    .handle((subject, failure) -> {
                        if (cause(failure) instanceof GoogleOidcProvider.InvalidIdentity) {
                            throw new Failure(FORBIDDEN, "invalid_calendar_identity");
                        }
                        if (failure != null) throw new CompletionException(failure);
                        if (!session.googleSubject().equals(subject)) throw new Failure(FORBIDDEN, "calendar_account_mismatch");
                        return grant.tokens();
                    });
        });
    }

    private void create(HttpRoutingContext context) {
        Owner owner = owner(context);
        if (owner == null) return;
        JsonObject event;
        try {
            event = event(context);
        } catch (RuntimeException invalid) {
            reply(context, CompletableFuture.failedFuture(new Failure(BAD_REQUEST, "invalid_event")));
            return;
        }
        reply(context, access(owner.key(), null).thenCompose(tokens -> google.createEvent(tokens.access(), event)
                .exceptionallyCompose(error -> {
                    if (cause(error) instanceof GoogleCalendarClient.ProviderFailure rejected && rejected.status == 401) {
                        return access(owner.key(), tokens.access()).thenCompose(fresh -> google.createEvent(fresh.access(), event));
                    }
                    return CompletableFuture.failedFuture(error);
                })).thenApply(result -> new Reply(CREATED, result, null)));
    }

    private CompletableFuture<OAuthConnectionStore.Tokens> access(String owner, String rejected) {
        return work(() -> {
            requireAvailable(owner);
            var tokens = store.get(owner);
            if (tokens == null) throw new Failure(CONFLICT, "connection_required");
            var flight = refreshing.get(owner);
            if (flight != null) return flight;

            if (tokens.expiresAt() - System.currentTimeMillis() > REFRESH_MARGIN
                    && !tokens.access().equals(rejected)) return CompletableFuture.completedFuture(tokens);

            var refresh = google.refresh(tokens.refresh()).handleAsync((next, error) -> {
                checkOpen();
                var current = store.get(owner);
                if (current == null) throw new Failure(CONFLICT, "connection_required");
                if (current != tokens) return current;
                try {
                    if (error != null) {
                        if (cause(error) instanceof GoogleCalendarClient.ProviderFailure rejectedGrant
                                && rejectedGrant.invalidGrant) {
                            store.remove(owner);
                            throw new Failure(CONFLICT, "reconnect_required");
                        }
                        throw new CompletionException(error);
                    }
                    store.put(owner, next);
                    return next;
                } catch (IOException failure) {
                    throw new CompletionException(failure);
                }
            }, worker);
            refreshing.put(owner, refresh);
            refresh.whenCompleteAsync((next, error) -> refreshing.remove(owner, refresh), worker);
            return refresh;
        }).thenCompose(result -> result);
    }

    private void disconnect(HttpRoutingContext context) {
        Owner identity = owner(context);
        if (identity == null) return;
        String owner = identity.key();
        reply(context, work(() -> {
            requireAvailable(owner);
            requireNoExchange(owner);
            disconnecting.add(owner);
            pending.values().removeIf(p -> owner.equals(p.owner.key()));
            var flight = refreshing.get(owner);
            return flight == null ? CompletableFuture.completedFuture(null) : flight.handle((value, error) -> null);
        }).thenCompose(settled -> settled.thenCompose(ignored -> work(() -> store.startRevocation(owner)))
                .thenCompose(token -> token == null ? CompletableFuture.completedFuture(true) : google.revoke(token)
                        .thenCompose(revoked -> work(() -> {
                            if (revoked) store.remove(owner);
                            return revoked;
                        })))
                .handleAsync((revoked, error) -> {
                    disconnecting.remove(owner);
                    if (error != null) throw new CompletionException(error);
                    return revoked ? new Reply(NO_CONTENT, null, null)
                            : new Reply(BAD_GATEWAY, new JsonObject().put("error", "disconnected_local_revocation_failed"), null);
                }, worker)));
    }

    private Owner owner(HttpRoutingContext context) {
        return owner(context, true);
    }

    private Owner owner(HttpRoutingContext context, boolean requireOrigin) {
        if (oidcLogin != null) {
            var session = oidcLogin.identity(context);
            if (session == null) {
                reply(context, CompletableFuture.failedFuture(new Failure(UNAUTHORIZED, "session_required")));
                return null;
            }
            if (requireOrigin && !oidcLogin.sameOrigin(context)) {
                reply(context, CompletableFuture.failedFuture(new Failure(FORBIDDEN, "invalid_origin")));
                return null;
            }
            return new Owner(new JsonArray().add(session.user()).add(session.googleSubject()).encode(), session);
        }
        if (context.data().get("oauthUserSubject") instanceof String subject) return new Owner(subject, null);
        reply(context, CompletableFuture.failedFuture(new Failure(FORBIDDEN, "user_access_required")));
        return null;
    }

    private void requireAvailable(String owner) {
        if (disconnecting.contains(owner)) throw new Failure(CONFLICT, "disconnect_in_progress");
    }

    private void requireNoExchange(String owner) {
        if (pending.values().stream().anyMatch(p -> p.inFlight && owner.equals(p.owner.key()))) {
            throw new Failure(CONFLICT, "authorization_in_progress");
        }
    }

    private <T> CompletableFuture<T> work(Callable<T> operation) {
        var result = new CompletableFuture<T>();
        try {
            worker.execute(() -> {
                try {
                    checkOpen();
                    result.complete(operation.call());
                } catch (Exception failure) {
                    result.completeExceptionally(failure);
                }
            });
        } catch (RejectedExecutionException unavailable) {
            result.completeExceptionally(unavailable);
        }
        return result;
    }

    private void checkOpen() {
        if (closed) throw new Failure(SERVICE_UNAVAILABLE, "connection_service_unavailable");
    }

    CompletableFuture<Void> close() {
        var completion = new CompletableFuture<Void>();
        Runnable closeResources = () -> {
            if (closed) {
                completion.complete(null);
                return;
            }
            closed = true;
            try {
                try {
                    google.close();
                } finally {
                    store.close();
                }
                completion.complete(null);
            } catch (IOException | RuntimeException failure) {
                completion.completeExceptionally(failure);
            }
        };
        try {
            worker.execute(closeResources);
        } catch (RejectedExecutionException stopped) {
            closeResources.run();
        }
        return completion;
    }

    private static void reply(HttpRoutingContext context, CompletableFuture<Reply> outcome) {
        reply(context, outcome, null);
    }

    private static void reply(HttpRoutingContext context, CompletableFuture<Reply> outcome, String browserReturn) {
        var channel = context.response().getChannelContext().channel();
        outcome.whenComplete((answer, error) -> channel.eventLoop().execute(() -> {
            if (!channel.isActive()) return;
            Throwable failure = cause(error);
            Reply result = answer;
            if (failure instanceof Failure local) {
                result = new Reply(local.status, new JsonObject().put("error", local.getMessage()), null);
            } else if (failure instanceof IOException || failure instanceof RejectedExecutionException) {
                result = new Reply(SERVICE_UNAVAILABLE, new JsonObject().put("error", "connection_service_unavailable"), null);
            } else if (failure != null) {
                result = new Reply(BAD_GATEWAY, new JsonObject().put("error", "calendar_provider_error"), null);
            }
            var response = context.response();
            response.headers().set(HttpHeaderNames.CACHE_CONTROL, "no-store").set("Referrer-Policy", "no-referrer");
            if (browserReturn != null) {
                String status = result.status().equals(OK) ? "connected" : result.body().getString("error", "calendar_provider_error");
                response.headers().set(HttpHeaderNames.LOCATION, BrowserReturn.location(browserReturn, "calendar", status));
                HttpUtil.endResponse(response, SEE_OTHER);
                return;
            }
            if (result.cookie() != null) response.headers().set(HttpHeaderNames.SET_COOKIE, result.cookie());
            if (result.body() == null) HttpUtil.endResponse(response, result.status());
            else HttpUtil.endResponse(response, result.status(), result.body());
        }));
    }

    private static JsonObject event(HttpRoutingContext context) {
        if (context.getBody() == null || context.getBody().length() > 8192) throw new IllegalArgumentException();
        JsonObject input = context.getBodyAsJsonObject();
        String summary = OAuthAuthorizationServerApplication.required(input, "summary");
        if (summary.length() > 500) throw new IllegalArgumentException();
        var start = OffsetDateTime.parse(OAuthAuthorizationServerApplication.required(input, "start"));
        var end = OffsetDateTime.parse(OAuthAuthorizationServerApplication.required(input, "end"));
        if (!end.isAfter(start)) throw new IllegalArgumentException();
        return new JsonObject().put("summary", summary)
                .put("start", new JsonObject().put("dateTime", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(start)))
                .put("end", new JsonObject().put("dateTime", DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(end)));
    }

    private static Throwable cause(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        return error;
    }

    private static String cookie(HttpRoutingContext context) {
        String result = null;
        for (String header : context.request().headers().getAll(HttpHeaderNames.COOKIE)) {
            for (String field : header.split(";")) {
                String item = field.strip();
                if (!item.startsWith(COOKIE + "=")) continue;
                String value = item.substring(COOKIE.length() + 1);
                if (result != null || !value.matches("[A-Za-z0-9_-]{43}")) return null;
                result = value;
            }
        }
        return result;
    }

    private static String randomValue() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return BASE64.encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return BASE64.encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    /**
     * Represents the result of a calendar connection operation.
     */
    private record Reply(HttpResponseStatus status, JsonObject body, String cookie) {}

    /**
     * Identifies the application user who owns a calendar connection.
     */
    private record Owner(String key, GoogleOidcLogin.SessionIdentity session) {}

    /**
     * Tracks a calendar link request until the browser returns.
     */
    private static final class Pending {
        final Owner owner;
        final String browser;
        final String verifier;
        final String nonce;
        final long expiresAt = System.nanoTime() + HANDSHAKE_TIME.toNanos();
        boolean inFlight;

        Pending(Owner owner, String browser, String verifier, String nonce) {
            this.owner = owner;
            this.browser = browser;
            this.verifier = verifier;
            this.nonce = nonce;
        }

        boolean expired() {
            return System.nanoTime() - expiresAt >= 0;
        }
    }

    /**
     * Carries the error that ends a calendar connection operation.
     */
    private static final class Failure extends RuntimeException {
        final HttpResponseStatus status;

        Failure(HttpResponseStatus status, String error) {
            super(error);
            this.status = status;
        }
    }
}
