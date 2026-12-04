package com.approok.auth;

import static io.netty.handler.codec.http.HttpHeaderNames.CACHE_CONTROL;
import static io.netty.handler.codec.http.HttpHeaderNames.COOKIE;
import static io.netty.handler.codec.http.HttpHeaderNames.LOCATION;
import static io.netty.handler.codec.http.HttpHeaderNames.ORIGIN;
import static io.netty.handler.codec.http.HttpHeaderNames.SET_COOKIE;
import static io.netty.handler.codec.http.HttpResponseStatus.BAD_GATEWAY;
import static io.netty.handler.codec.http.HttpResponseStatus.BAD_REQUEST;
import static io.netty.handler.codec.http.HttpResponseStatus.FORBIDDEN;
import static io.netty.handler.codec.http.HttpResponseStatus.OK;
import static io.netty.handler.codec.http.HttpResponseStatus.SEE_OTHER;
import static io.netty.handler.codec.http.HttpResponseStatus.SERVICE_UNAVAILABLE;
import static io.netty.handler.codec.http.HttpResponseStatus.UNAUTHORIZED;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.function.BiConsumer;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import com.approok.core.json.JsonObject;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.route.HttpRouteMatcher;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Provides browser sign-in and application-local sessions for configured Google identities. */
final class GoogleOidcLogin implements AutoCloseable {
    private static final String LOGIN = "/oidc/login/google";
    private static final String CALLBACK = "/oidc/callback/google";
    private static final String SESSION = "/oidc/session";
    private static final String FLOW_COOKIE = "__Host-approok-oidc-flow";
    private static final String SESSION_COOKIE = "__Host-approok-oidc-session";
    private static final Duration FLOW_TIME = Duration.ofMinutes(5);
    private static final Duration SESSION_TIME = Duration.ofMinutes(30);
    static final int MAX_EXCHANGES = 8;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Pattern SECRET = Pattern.compile("[A-Za-z0-9_-]{43}");

    private final GoogleOidcProvider provider;
    private final String returnPath;
    private final Map<String, String> usersBySubject;
    private final Map<String, Login> logins = new HashMap<>();
    private final Map<String, Session> sessions = new HashMap<>();
    private final Semaphore exchangeSlots = new Semaphore(MAX_EXCHANGES);
    private boolean closed;

    GoogleOidcLogin(JsonObject options, HttpServerConfig endpoint, URI discoveryUri) {
        JsonObject google = options.getJsonObject("google");
        if (google == null) throw new IllegalArgumentException("oidcLogin.google is required");
        usersBySubject = users(google.getJsonObject("users"));
        returnPath = options.getString("returnPath");
        provider = new GoogleOidcProvider(google, discoveryUri);
        try {
            validateEndpoint(endpoint);
        } catch (RuntimeException invalid) {
            provider.close();
            throw invalid;
        }
    }

    private static Map<String, String> users(JsonObject users) {
        if (users == null || users.size() == 0) throw new IllegalArgumentException("oidcLogin.google.users is required");
        var mapped = new HashMap<String, String>();
        for (String user : users.fieldNames()) {
            String subject = users.getString(user);
            if (user.isBlank() || user.length() > 255 || !GoogleOidcProvider.validSubject(subject)
                    || mapped.putIfAbsent(subject, user) != null) {
                throw new IllegalArgumentException("OIDC mappings require local user IDs and unique Google subjects");
            }
        }
        return Map.copyOf(mapped);
    }

    void validateEndpoint(HttpServerConfig endpoint) {
        BrowserReturn.path(endpoint, returnPath);
        String callbackPath = path(endpoint, CALLBACK);
        if (!endpoint.isSsl() || endpoint.isWebSocketEnabled() || callbackPath.startsWith("//")
                || !provider.redirectUri().getRawPath().equals(callbackPath)) {
            throw new IllegalArgumentException("OIDC login requires HTTPS and a redirectUri matching the configured callback path");
        }
    }

    void register(RestAPIApplication app) {
        var router = app.getRouter();
        var endpoint = app.getEndPointConfig();
        String browserReturn = BrowserReturn.path(endpoint, returnPath);
        String sessionPath = path(endpoint, SESSION);
        router.browserAuthenticationGet(LOGIN, context -> begin(context, browserReturn));
        router.browserAuthenticationGet(CALLBACK, context -> callback(context, browserReturn, sessionPath));
        router.browserAuthenticationGet(SESSION, this::session);
    }

    private void begin(HttpRoutingContext context, String browserReturn) {
        String browser = cookie(context, FLOW_COOKIE);
        finish(context, provider::endpoints, (endpoints, failure) -> {
            if (failure != null) {
                failLogin(context, BAD_GATEWAY, "identity_provider_unavailable", browserReturn);
                return;
            }
            String state = secret();
            var login = new Login(state, secret(), secret(), endpoints, System.nanoTime() + FLOW_TIME.toNanos());
            String binding = browser == null ? secret() : browser;
            if (!saveLogin(binding, login)) {
                failLogin(context, SERVICE_UNAVAILABLE, "login_unavailable", browserReturn);
                return;
            }
            setCookie(context, FLOW_COOKIE, binding, FLOW_TIME.toSeconds());
            redirect(context, provider.authorizationUrl(endpoints, state, login.nonce(), challenge(login.verifier())));
        });
    }

    private void callback(HttpRoutingContext context, String browserReturn, String sessionPath) {
        Map<String, String> parameters;
        try {
            parameters = OAuthAuthorizationServerApplication.form(URI.create(context.request().uri()).getRawQuery());
        } catch (IllegalArgumentException invalid) {
            failLogin(context, BAD_REQUEST, "invalid_login_response", browserReturn);
            return;
        }
        String browser = cookie(context, FLOW_COOKIE);
        var login = consumeLogin(browser, parameters.get("state"));
        if (login == null) {
            failLogin(context, BAD_REQUEST, "invalid_login_state", browserReturn);
            return;
        }
        setCookie(context, FLOW_COOKIE, "", 0);
        String issuer = parameters.get("iss");
        String code = parameters.get("code");
        if (parameters.containsKey("error") || code == null || code.isBlank() || code.length() > 4096
                || (issuer != null && !GoogleOidcProvider.googleIssuer(issuer))) {
            failLogin(context, BAD_REQUEST, "invalid_login_response", browserReturn);
            return;
        }
        if (!exchangeSlots.tryAcquire()) {
            failLogin(context, SERVICE_UNAVAILABLE, "login_busy", browserReturn);
            return;
        }

        String previous = cookie(context, SESSION_COOKIE);
        finish(context, () -> exchange(login, code), (subject, failure) -> {
            if (failure != null) {
                if (failure instanceof GoogleOidcProvider.InvalidIdentity) {
                    failLogin(context, UNAUTHORIZED, "invalid_identity", browserReturn);
                } else {
                    failLogin(context, BAD_GATEWAY, "identity_provider_unavailable", browserReturn);
                }
                return;
            }
            String user = usersBySubject.get(subject);
            if (user == null) {
                failLogin(context, FORBIDDEN, "identity_not_linked", browserReturn);
                return;
            }
            String session = openSession(previous, user, subject);
            if (session == null) {
                failLogin(context, SERVICE_UNAVAILABLE, "session_unavailable", browserReturn);
                return;
            }
            setCookie(context, SESSION_COOKIE, session, SESSION_TIME.toSeconds());
            redirect(context, browserReturn == null ? sessionPath : BrowserReturn.location(browserReturn, "login", "connected"));
        });
    }

    private CompletableFuture<String> exchange(Login login, String code) {
        try {
            return provider.subject(login.endpoints(), code, login.verifier(), login.nonce())
                    .whenComplete((subject, failure) -> exchangeSlots.release());
        } catch (RuntimeException failure) {
            exchangeSlots.release();
            throw failure;
        }
    }

    private void session(HttpRoutingContext context) {
        var session = identity(context);
        if (session == null) {
            fail(context, UNAUTHORIZED, "session_required");
            return;
        }
        noStore(context);
        HttpUtil.endResponse(context.response(), OK, new JsonObject().put("userId", session.user()));
    }

    SessionIdentity identity(HttpRoutingContext context) {
        return sessionIdentity(cookie(context, SESSION_COOKIE));
    }

    boolean active(SessionIdentity identity) {
        return identity.equals(sessionIdentity(identity.id()));
    }

    boolean matchesOrigin(URI uri) {
        URI callback = provider.redirectUri();
        return "https".equalsIgnoreCase(uri.getScheme()) && callback.getHost().equalsIgnoreCase(uri.getHost())
                && originPort(callback) == originPort(uri) && uri.getRawUserInfo() == null;
    }

    boolean sameOrigin(HttpRoutingContext context) {
        var origins = context.request().headers().getAll(ORIGIN);
        if (origins.size() != 1) return false;
        try {
            var origin = URI.create(origins.getFirst());
            return matchesOrigin(origin) && "".equals(origin.getRawPath()) && origin.getRawQuery() == null
                    && origin.getRawFragment() == null;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static int originPort(URI uri) { return uri.getPort() == -1 ? 443 : uri.getPort(); }

    CompletableFuture<String> verifyIdentity(String idToken, String accessToken, String nonce, String audience) {
        return provider.verifyIdentity(idToken, accessToken, nonce, audience);
    }

    private synchronized boolean saveLogin(String browser, Login login) {
        logins.values().removeIf(value -> expired(value.expiresAt()));
        if (closed || (logins.size() >= 1024 && !logins.containsKey(browser))) return false;
        logins.put(browser, login);
        return true;
    }

    private synchronized Login consumeLogin(String browser, String state) {
        Login login = logins.get(browser);
        if (login == null || expired(login.expiresAt()) || !login.state().equals(state)) return null;
        return logins.remove(browser);
    }

    private synchronized String openSession(String previous, String user, String googleSubject) {
        sessions.values().removeIf(value -> expired(value.expiresAt()));
        if (closed || (sessions.size() >= 4096 && !sessions.containsKey(previous))) return null;
        sessions.remove(previous);
        String id = secret();
        sessions.put(id, new Session(new SessionIdentity(id, user, googleSubject), System.nanoTime() + SESSION_TIME.toNanos()));
        return id;
    }

    private synchronized SessionIdentity sessionIdentity(String id) {
        var session = sessions.get(id);
        if (session == null) return null;
        if (expired(session.expiresAt())) {
            sessions.remove(id);
            return null;
        }
        return session.identity();
    }

    private static boolean expired(long deadline) { return System.nanoTime() - deadline >= 0; }

    private static <T> void finish(HttpRoutingContext context, Supplier<CompletableFuture<T>> operation,
            BiConsumer<T, Throwable> done) {
        var channel = context.response().getChannelContext().channel();
        try {
            operation.get().whenComplete((value, error) -> {
                try {
                    channel.eventLoop().execute(() -> {
                        if (channel.isActive()) done.accept(value, error instanceof CompletionException ? error.getCause() : error);
                    });
                } catch (RejectedExecutionException stopped) {
                    // The HTTP listener is shutting down and cannot send a response.
                }
            });
        } catch (RuntimeException error) {
            done.accept(null, error);
        }
    }

    private static void setCookie(HttpRoutingContext context, String name, String value, long maxAge) {
        context.response().headers().add(SET_COOKIE, name + "=" + value + "; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=" + maxAge);
    }

    private static String cookie(HttpRoutingContext context, String name) {
        String result = null;
        String prefix = name + "=";
        for (String header : context.request().headers().getAll(COOKIE)) {
            for (String field : header.split(";")) {
                String item = field.strip();
                if (!item.startsWith(prefix)) continue;
                String value = item.substring(prefix.length());
                if (result != null || !SECRET.matcher(value).matches()) return null;
                result = value;
            }
        }
        return result;
    }

    private static void noStore(HttpRoutingContext context) {
        context.response().headers().set(CACHE_CONTROL, "no-store").set("Referrer-Policy", "no-referrer");
    }

    private static void redirect(HttpRoutingContext context, String target) {
        noStore(context);
        context.response().headers().set(LOCATION, target);
        HttpUtil.endResponse(context.response(), SEE_OTHER);
    }

    private static void fail(HttpRoutingContext context, HttpResponseStatus status, String error) {
        noStore(context);
        HttpUtil.endResponse(context.response(), status, new JsonObject().put("error", error));
    }

    private static void failLogin(HttpRoutingContext context, HttpResponseStatus status, String error, String browserReturn) {
        if (browserReturn == null) fail(context, status, error);
        else redirect(context, BrowserReturn.location(browserReturn, "login", error));
    }

    private static String path(HttpServerConfig endpoint, String route) {
        String root = HttpRouteMatcher.path(endpoint.getRootPath());
        return "/".equals(root) ? route : root + route;
    }

    private static String secret() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return URL_ENCODER.encodeToString(bytes);
    }

    private static String challenge(String verifier) {
        try {
            return URL_ENCODER.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 unavailable", unavailable);
        }
    }

    @Override public synchronized void close() {
        closed = true;
        logins.clear();
        sessions.clear();
        provider.close();
    }

    /**
     * Tracks a browser login attempt until its callback completes.
     */
    private record Login(String state, String nonce, String verifier, GoogleOidcProvider.Endpoints endpoints, long expiresAt) {}
    /**
     * Associates a user identity with an active browser session.
     */
    private record Session(SessionIdentity identity, long expiresAt) {}
    /**
     * Describes the user identity stored for a browser session.
     */
    record SessionIdentity(String id, String user, String googleSubject) {
        @Override public String toString() { return "CRM session identity"; }
    }
}
