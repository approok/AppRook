package com.approok.auth;

import static io.netty.handler.codec.http.HttpHeaderNames.CACHE_CONTROL;
import static io.netty.handler.codec.http.HttpHeaderNames.COOKIE;
import static io.netty.handler.codec.http.HttpHeaderNames.LOCATION;
import static io.netty.handler.codec.http.HttpHeaderNames.ORIGIN;
import static io.netty.handler.codec.http.HttpHeaderNames.SET_COOKIE;
import static io.netty.handler.codec.http.HttpResponseStatus.BAD_REQUEST;
import static io.netty.handler.codec.http.HttpResponseStatus.FORBIDDEN;
import static io.netty.handler.codec.http.HttpResponseStatus.OK;
import static io.netty.handler.codec.http.HttpResponseStatus.SEE_OTHER;
import static io.netty.handler.codec.http.HttpResponseStatus.SERVICE_UNAVAILABLE;
import static io.netty.handler.codec.http.HttpResponseStatus.TOO_MANY_REQUESTS;
import static io.netty.handler.codec.http.HttpResponseStatus.UNAUTHORIZED;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.regex.Pattern;

import com.approok.core.json.JsonObject;
import com.approok.security.BasicAuthProvider;
import com.approok.security.SecureObject;
import com.approok.security.type.SecureObjectType;
import com.approok.security.user.AbstractUser;
import com.approok.security.user.User;
import com.approok.security.user.UserRepository;
import com.approok.web.HttpUtil;
import com.approok.web.http.HttpRoutingContext;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/** Issues short-lived, single-use codes after browser sign-in and consent. */
final class OAuthAuthorizationCodeFlow {
    static final String GRANT = "authorization_code";
    static final String AUTHORIZE_PATH = "/oauth2/authorize";
    private static final String LOGIN_PATH = AUTHORIZE_PATH + "/login";
    private static final String CONSENT_PATH = AUTHORIZE_PATH + "/consent";
    private static final String BROWSER_COOKIE = "__Host-approok-oauth";
    private static final long FLOW_LIFETIME = Duration.ofMinutes(5).toNanos();
    private static final long CODE_LIFETIME = Duration.ofMinutes(1).toNanos();
    private static final int MAX_PENDING = 1024;
    private static final int LOGIN_ATTEMPTS_PER_MINUTE = 10;
    private static final Pattern RANDOM_VALUE = Pattern.compile("[A-Za-z0-9_-]{43}");
    private static final Pattern VERIFIER = Pattern.compile("[A-Za-z0-9._~-]{43,128}");
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Base64.Encoder BASE64 = Base64.getUrlEncoder().withoutPadding();

    private final URI issuer;
    private final Map<String, OAuthAuthorizationServerApplication.Client> clients;
    private final BasicAuthProvider passwords = new BasicAuthProvider();
    private final Set<String> usernames;
    private final Map<String, LoginAttempts> loginAttempts = new HashMap<>();
    private final Map<String, Flow> flows = new HashMap<>();
    private final Map<String, Code> codes = new HashMap<>();

    OAuthAuthorizationCodeFlow(OAuthAuthorizationServerApplication application, URI issuer,
            Map<String, OAuthAuthorizationServerApplication.Client> clients, JsonObject login) {
        this.issuer = issuer;
        this.clients = clients;
        JsonObject users = login == null ? null : login.getJsonObject("users");
        if (users == null || users.fieldNames().isEmpty()) {
            throw new IllegalArgumentException("Authorization Code requires userLogin.users");
        }

        var usersById = new HashSet<String>();
        var configuredUsers = new ArrayList<User>();
        for (String username : users.fieldNames()) {
            if (username.isBlank() || username.length() > 256) throw new IllegalArgumentException("Invalid login username");
            JsonObject entry = users.getJsonObject(username);
            if (entry == null) throw new IllegalArgumentException("Invalid OAuth login user");
            String subject = OAuthAuthorizationServerApplication.required(entry, "id");
            if (!usersById.add(subject) || clients.containsKey(subject)) {
                throw new IllegalArgumentException("OAuth login user IDs must be unique and distinct from client IDs");
            }
            SecureObject password = SecureObject.fromPasswordVerifier(
                    OAuthAuthorizationServerApplication.required(entry, "passwordVerifier"));
            if (password.getType() != SecureObjectType.PBKDF2) {
                throw new IllegalArgumentException("OAuth login users require a PBKDF2 password verifier");
            }
            var user = new AbstractUser() {};
            user.setId(subject);
            user.setUserName(username);
            user.setPassword(password);
            configuredUsers.add(user);
        }
        usernames = Set.copyOf(users.fieldNames());
        var repository = new UserRepository() {
            @Override public void initUsers() {
                setUsers(List.copyOf(configuredUsers));
            }
        };
        repository.initUsers();
        passwords.setContext(application);
        passwords.setUserRepository(repository);
    }

    void register(OAuthAuthorizationServerApplication application) {
        var router = application.getRouter();
        router.route(HttpMethod.GET, AUTHORIZE_PATH).handler(this::authorize);
        router.route(HttpMethod.POST, LOGIN_PATH).handler(this::login);
        router.route(HttpMethod.POST, CONSENT_PATH).handler(this::consent);
    }

    private void authorize(HttpRoutingContext context) {
        Map<String, String> parameters;
        try {
            parameters = OAuthAuthorizationServerApplication.form(URI.create(context.request().uri()).getRawQuery());
        } catch (IllegalArgumentException invalid) {
            page(context, BAD_REQUEST, "Invalid authorization request", "");
            return;
        }
        String clientId = parameters.get("client_id");
        String redirectUri = parameters.get("redirect_uri");
        var client = clientId == null ? null : clients.get(clientId);
        if (client == null || redirectUri == null || !client.redirectUris().contains(redirectUri)) {
            page(context, BAD_REQUEST, "Invalid authorization request", "");
            return;
        }

        String state = parameters.get("state");
        if (!client.grants().contains(GRANT)) {
            redirect(context, redirectUri, state, "error", "unauthorized_client");
            return;
        }
        String responseType = parameters.get("response_type");
        if (!"code".equals(responseType)) {
            redirect(context, redirectUri, state, "error", responseType == null ? "invalid_request" : "unsupported_response_type");
            return;
        }
        String challenge = parameters.get("code_challenge");
        if (!"S256".equals(parameters.get("code_challenge_method"))
                || challenge == null || !RANDOM_VALUE.matcher(challenge).matches()) {
            redirect(context, redirectUri, state, "error", "invalid_request");
            return;
        }
        String scope = client.allowedScope(parameters.get("scope"));
        if (scope == null) {
            redirect(context, redirectUri, state, "error", "invalid_scope");
            return;
        }
        String browser = browserCookie(context);
        if (browser == null) {
            browser = randomValue();
            context.response().headers().set(SET_COOKIE,
                    BROWSER_COOKIE + "=" + browser + "; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=300");
        }
        var request = new AuthorizationRequest(clientId, redirectUri, state, challenge, scope);
        loginPage(context, new Flow(request, browser, null, System.nanoTime() + FLOW_LIFETIME), OK, "");
    }

    private void login(HttpRoutingContext context) {
        Map<String, String> fields = browserForm(context);
        if (fields == null) return;
        Flow flow = takeFlow(fields.get("flow"), browserCookie(context), false);
        if (flow == null) {
            page(context, BAD_REQUEST, "Authorization request expired", "");
            return;
        }
        String username = fields.get("username");
        String password = fields.get("password");
        if (username == null || !usernames.contains(username)
                || password == null || password.isEmpty() || password.length() > 1024) {
            loginPage(context, flow, UNAUTHORIZED, "Sign-in failed.");
            return;
        }
        if (!allowLoginAttempt(username)) {
            loginPage(context, flow, TOO_MANY_REQUESTS, "Too many sign-in attempts. Try again later.");
            return;
        }

        passwords.authenticate(username, password, result -> {
            if (!context.response().getChannelContext().channel().isActive()) return;
            if (result.failed()) {
                if (result.cause() instanceof RejectedExecutionException) {
                    loginPage(context, flow, SERVICE_UNAVAILABLE, "Authorization temporarily unavailable.");
                } else {
                    loginPage(context, flow, UNAUTHORIZED, "Sign-in failed.");
                }
                return;
            }
            synchronized (this) {
                loginAttempts.remove(username);
            }
            var approvedUser = new Flow(flow.request(), flow.browser(), result.result().getId(), flow.expiresAt());
            String id = storeFlow(approvedUser);
            if (id == null) {
                page(context, SERVICE_UNAVAILABLE, "Authorization temporarily unavailable", "");
                return;
            }
            StringBuilder scopes = new StringBuilder();
            for (String scope : flow.request().scope().split(" ")) {
                scopes.append("<li>").append(html(scope)).append("</li>");
            }
            page(context, OK, "Authorize application", """
                    <p><strong>%s</strong> requests access for <strong>%s</strong>.</p>
                    <ul>%s</ul>
                    <form method="post" action="%s">
                      <input type="hidden" name="flow" value="%s">
                      <button type="submit" name="decision" value="approve">Approve</button>
                      <button type="submit" name="decision" value="deny">Deny</button>
                    </form>
                    """.formatted(html(flow.request().clientId()), html(username), scopes, CONSENT_PATH, id),
                    URI.create(flow.request().redirectUri()));
        });
    }

    private void consent(HttpRoutingContext context) {
        Map<String, String> fields = browserForm(context);
        if (fields == null) return;
        String decision = fields.get("decision");
        if (!"approve".equals(decision) && !"deny".equals(decision)) {
            page(context, BAD_REQUEST, "Invalid consent decision", "");
            return;
        }
        Flow flow = takeFlow(fields.get("flow"), browserCookie(context), true);
        if (flow == null) {
            page(context, BAD_REQUEST, "Authorization request expired", "");
            return;
        }
        AuthorizationRequest request = flow.request();
        if ("deny".equals(decision)) {
            redirect(context, request.redirectUri(), request.state(), "error", "access_denied");
            return;
        }
        String code = storeCode(new Code(request, flow.subject(), System.nanoTime() + CODE_LIFETIME));
        if (code == null) {
            redirect(context, request.redirectUri(), request.state(), "error", "temporarily_unavailable");
            return;
        }
        redirect(context, request.redirectUri(), request.state(), "code", code);
    }

    synchronized Exchange exchange(String clientId, String code, String redirectUri, String verifier) {
        if (code == null || !RANDOM_VALUE.matcher(code).matches()
                || verifier == null || !VERIFIER.matcher(verifier).matches()) return null;
        Code registered = codes.get(code);
        if (registered == null) return null;
        if (expired(registered.expiresAt())) {
            codes.remove(code);
            return null;
        }
        var request = registered.request();
        if (!request.clientId().equals(clientId) || !request.redirectUri().equals(redirectUri)
                || !MessageDigest.isEqual(request.challenge().getBytes(StandardCharsets.US_ASCII),
                        challenge(verifier).getBytes(StandardCharsets.US_ASCII))) return null;
        codes.remove(code);
        return new Exchange(registered.subject(), request.scope());
    }

    private Map<String, String> browserForm(HttpRoutingContext context) {
        var origins = context.request().headers().getAll(ORIGIN);
        if (origins.size() != 1 || !sameOrigin(origins.getFirst())) {
            page(context, FORBIDDEN, "Invalid authorization origin", "");
            return null;
        }
        try {
            return OAuthAuthorizationServerApplication.bodyForm(context);
        } catch (IllegalArgumentException invalid) {
            page(context, BAD_REQUEST, "Invalid authorization form", "");
            return null;
        }
    }

    private boolean sameOrigin(String value) {
        try {
            URI origin = URI.create(value);
            return origin.getHost() != null && issuer.getHost().equalsIgnoreCase(origin.getHost())
                    && "https".equalsIgnoreCase(origin.getScheme()) && origin.getRawPath().isEmpty()
                    && origin.getRawUserInfo() == null && origin.getRawQuery() == null && origin.getRawFragment() == null
                    && (origin.getPort() == -1 ? 443 : origin.getPort()) == (issuer.getPort() == -1 ? 443 : issuer.getPort());
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private synchronized String storeFlow(Flow flow) {
        flows.values().removeIf(v -> expired(v.expiresAt()));
        if (expired(flow.expiresAt()) || flows.size() >= MAX_PENDING) return null;
        String id = randomValue();
        flows.put(id, flow);
        return id;
    }

    private synchronized Flow takeFlow(String id, String browser, boolean hasUser) {
        Flow flow = flows.get(id);
        if (flow == null || expired(flow.expiresAt()) || !flow.browser().equals(browser)
                || (flow.subject() != null) != hasUser) return null;
        flows.remove(id);
        return flow;
    }

    private synchronized String storeCode(Code code) {
        codes.values().removeIf(v -> expired(v.expiresAt()));
        if (codes.size() >= MAX_PENDING) return null;
        String id = randomValue();
        codes.put(id, code);
        return id;
    }

    private synchronized boolean allowLoginAttempt(String user) {
        LoginAttempts previous = loginAttempts.get(user);
        if (previous == null || expired(previous.expiresAt())) {
            loginAttempts.put(user, new LoginAttempts(1, System.nanoTime() + CODE_LIFETIME));
            return true;
        }
        if (previous.count() >= LOGIN_ATTEMPTS_PER_MINUTE) return false;
        loginAttempts.put(user, new LoginAttempts(previous.count() + 1, previous.expiresAt()));
        return true;
    }

    private static boolean expired(long time) {
        return System.nanoTime() - time >= 0;
    }

    private void loginPage(HttpRoutingContext context, Flow flow, HttpResponseStatus status, String message) {
        String id = storeFlow(flow);
        if (id == null) {
            page(context, SERVICE_UNAVAILABLE, "Authorization temporarily unavailable", "");
            return;
        }
        page(context, status, "Sign in", """
                <p>Continue to authorize <strong>%s</strong>.</p>
                <p>%s</p>
                <form method="post" action="%s">
                  <input type="hidden" name="flow" value="%s">
                  <label>Username <input name="username" autocomplete="username" required></label>
                  <label>Password <input type="password" name="password" autocomplete="current-password" required></label>
                  <button type="submit">Sign in</button>
                </form>
                """.formatted(html(flow.request().clientId()), html(message), LOGIN_PATH, id));
    }

    private static void page(HttpRoutingContext context, HttpResponseStatus status, String title, String body) {
        page(context, status, title, body, null);
    }

    private static void page(HttpRoutingContext context, HttpResponseStatus status, String title, String body,
            URI registeredRedirect) {
        // Chromium applies form-action to the consent POST's redirect as well as to the initial submission.
        String formTargets = registeredRedirect == null ? "'self'"
                : "'self' " + registeredRedirect.getScheme() + "://" + registeredRedirect.getRawAuthority();
        context.response().headers().set(CACHE_CONTROL, "no-store")
                .set("Referrer-Policy", "same-origin")
                .set("Content-Security-Policy", "default-src 'none'; form-action " + formTargets
                        + "; base-uri 'none'; frame-ancestors 'none'")
                .set("X-Content-Type-Options", "nosniff");
        HttpUtil.endResponse(context.response(), status, "text/html; charset=utf-8",
                ("<!doctype html><html lang=\"en\"><meta charset=\"utf-8\"><title>" + title
                        + "</title><main><h1>" + title + "</h1>" + body + "</main></html>")
                        .getBytes(StandardCharsets.UTF_8));
    }

    private void redirect(HttpRoutingContext context, String redirectUri, String state, String name, String value) {
        String location = redirectUri + (redirectUri.contains("?") ? "&" : "?") + name + "=" + encoded(value)
                + (state == null ? "" : "&state=" + encoded(state)) + "&iss=" + encoded(issuer.toString());
        context.response().headers().set(CACHE_CONTROL, "no-store")
                .set("Referrer-Policy", "no-referrer").set(LOCATION, location);
        HttpUtil.endResponse(context.response(), SEE_OTHER);
    }

    private static String encoded(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String browserCookie(HttpRoutingContext context) {
        String result = null;
        for (String header : context.request().headers().getAll(COOKIE)) {
            for (String field : header.split(";")) {
                String cookie = field.strip();
                if (!cookie.startsWith(BROWSER_COOKIE + "=")) continue;
                String value = cookie.substring(BROWSER_COOKIE.length() + 1);
                if (result != null || !RANDOM_VALUE.matcher(value).matches()) return null;
                result = value;
            }
        }
        return result;
    }

    private static String html(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&#39;");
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
     * Holds the validated settings for one authorization request.
     */
    private record AuthorizationRequest(String clientId, String redirectUri, String state, String challenge, String scope) {}
    /**
     * Tracks the browser steps that precede authorization code issuance.
     */
    private record Flow(AuthorizationRequest request, String browser, String subject, long expiresAt) {}
    /**
     * Associates an issued authorization code with the client and resolved identity.
     */
    private record Code(AuthorizationRequest request, String subject, long expiresAt) {}
    /**
     * Tracks login attempts for an authorization flow.
     */
    private record LoginAttempts(int count, long expiresAt) {}
    /**
     * Holds the input for exchanging an authorization code for an access token.
     */
    record Exchange(String subject, String scope) {}
}
