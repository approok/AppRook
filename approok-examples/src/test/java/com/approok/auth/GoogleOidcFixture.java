package com.approok.auth;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import com.approok.core.SslConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.security.OAuthAccessTokens;
import com.auth0.jwt.JWT;
import com.auth0.jwt.algorithms.Algorithm;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/** Local Google-compatible metadata, authorization, token and key endpoints for login tests. */
final class GoogleOidcFixture implements AutoCloseable {
    static final String CLIENT_ID = "crm-google-login";
    static final String CLIENT_SECRET = UUID.randomUUID().toString();
    static final String ADA = "fixture-subject-a";
    static final String LINUS = "fixture-subject-b";
    static final String CALENDAR_CLIENT_ID = "crm-google-calendar";
    static final String CALENDAR_SECRET = UUID.randomUUID().toString();
    private static final String EVENTS_PATH = "/calendar/v3/calendars/primary/events";
    private static final String CALENDAR_SCOPE = "https://www.googleapis.com/auth/calendar.events.owned";
    private static final String ISSUER = "https://accounts.google.com";
    private static final String KID = "google-test-key";
    private static final String ROTATED_KID = "google-rotated-test-key";
    private static final String ACCESS_TOKEN = "fixture-access-token";
    private final KeyPair signing;
    private final KeyPair otherSigner;
    private final ConcurrentHashMap<String, Code> codes = new ConcurrentHashMap<>();
    private final Map<String, Code> calendarCodes = new ConcurrentHashMap<>();
    private final Map<String, String> calendarAccess = new ConcurrentHashMap<>();
    private final Map<String, String> calendarRefresh = new ConcurrentHashMap<>();
    private final HttpsServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    final AtomicInteger exchanges = new AtomicInteger();
    final AtomicInteger discoveryRequests = new AtomicInteger();
    final AtomicInteger keyRequests = new AtomicInteger();
    final AtomicBoolean rotated = new AtomicBoolean();
    final CountDownLatch slowExchanges = new CountDownLatch(GoogleOidcLogin.MAX_EXCHANGES);
    final CountDownLatch releaseExchanges = new CountDownLatch(1);
    final Map<String, String> meetings = new ConcurrentHashMap<>();
    final AtomicInteger calendarRefreshes = new AtomicInteger();

    GoogleOidcFixture(SslConfig credentials) throws Exception {
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        signing = generator.generateKeyPair();
        otherSigner = generator.generateKeyPair();
        var store = KeyStore.getInstance(credentials.getKeyStoreFilePath().toFile(), credentials.getKeyStorePassword().toCharArray());
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(store, credentials.getKeyStorePassword().toCharArray());
        var tls = SSLContext.getInstance("TLS");
        tls.init(managers.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(executor);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.createContext("/discovery", this::discovery);
        server.createContext("/authorize", this::authorize);
        server.createContext("/token", this::token);
        server.createContext("/keys", this::keys);
        server.createContext("/calendar/authorize", this::calendarAuthorize);
        server.createContext("/calendar/token", this::calendarToken);
        server.createContext("/calendar/revoke", this::calendarRevoke);
        server.createContext(EVENTS_PATH, this::calendarEvent);
        server.start();
    }

    URI discoveryUri() { return URI.create(origin() + "/discovery"); }

    GoogleCalendarClient.Endpoints calendarEndpoints() {
        return new GoogleCalendarClient.Endpoints(URI.create(origin() + "/calendar/authorize"),
                URI.create(origin() + "/calendar/token"), URI.create(origin() + "/calendar/revoke"), URI.create(origin() + EVENTS_PATH));
    }

    private String origin() { return "https://127.0.0.1:" + server.getAddress().getPort(); }

    private void discovery(HttpExchange exchange) throws IOException {
        try (exchange) {
            discoveryRequests.incrementAndGet();
            reply(exchange, 200, new JsonObject().put("issuer", ISSUER).put("authorization_endpoint", origin() + "/authorize")
                    .put("token_endpoint", origin() + "/token").put("jwks_uri", origin() + "/keys"));
        }
    }

    private void keys(HttpExchange exchange) throws IOException {
        try (exchange) {
            keyRequests.incrementAndGet();
            exchange.getResponseHeaders().set("Cache-Control", "public, max-age=120");
            var keys = new JsonArray().add(OAuthAccessTokens.publicJwk((RSAPublicKey) signing.getPublic(), KID));
            if (rotated.get()) keys.add(OAuthAccessTokens.publicJwk((RSAPublicKey) otherSigner.getPublic(), ROTATED_KID));
            reply(exchange, 200, new JsonObject().put("keys", keys));
        }
    }

    private void authorize(HttpExchange exchange) throws IOException {
        try (exchange) {
            var request = OAuthAuthorizationServerApplication.form(exchange.getRequestURI().getRawQuery());
            String state = request.getOrDefault("state", "");
            String nonce = request.getOrDefault("nonce", "");
            String challenge = request.getOrDefault("code_challenge", "");
            String redirect = request.get("redirect_uri");
            if (!"GET".equals(exchange.getRequestMethod()) || !CLIENT_ID.equals(request.get("client_id"))
                    || !"code".equals(request.get("response_type")) || !"openid".equals(request.get("scope"))
                    || !"S256".equals(request.get("code_challenge_method")) || !"select_account".equals(request.get("prompt"))
                    || redirect == null || state.length() != 43 || nonce.length() != 43 || state.equals(nonce) || challenge.length() != 43) {
                reply(exchange, 400, new JsonObject().put("error", "invalid_request"));
                return;
            }
            String code = UUID.randomUUID().toString();
            codes.put(code, new Code(redirect, nonce, challenge, request.get("account")));
            exchange.getResponseHeaders().set("Location", redirect + "?code=" + code + "&state=" + state);
            exchange.sendResponseHeaders(302, -1);
        }
    }

    private void token(HttpExchange exchange) throws IOException {
        try (exchange) {
            var form = OAuthAuthorizationServerApplication.form(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            var code = codes.remove(form.getOrDefault("code", ""));
            if (code == null || !"authorization_code".equals(form.get("grant_type")) || !"POST".equals(exchange.getRequestMethod())
                    || !CLIENT_ID.equals(form.get("client_id")) || !CLIENT_SECRET.equals(form.get("client_secret"))
                    || !code.redirect().equals(form.get("redirect_uri"))
                    || !code.challenge().equals(challenge(form.getOrDefault("code_verifier", "")))) {
                reply(exchange, 400, new JsonObject().put("error", "invalid_grant"));
                return;
            }
            exchanges.incrementAndGet();
            String mode = code.account();
            if ("slow".equals(mode)) {
                slowExchanges.countDown();
                try {
                    if (!releaseExchanges.await(8, TimeUnit.SECONDS)) {
                        reply(exchange, 503, new JsonObject().put("error", "fixture_wait_expired"));
                        return;
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            Instant now = Instant.now();
            boolean newKey = "rotated".equals(mode);
            var key = (RSAPrivateKey) (newKey || "signature".equals(mode) ? otherSigner : signing).getPrivate();
            String token = JWT.create().withKeyId(newKey ? ROTATED_KID : KID)
                    .withIssuer("issuer".equals(mode) ? "https://other.example" : ISSUER)
                    .withSubject("linus".equals(mode) ? LINUS : "unknown".equals(mode) ? "fixture-subject-unmapped" : ADA)
                    .withAudience("audience".equals(mode) ? "other-client" : CLIENT_ID)
                    .withClaim("azp", "azp".equals(mode) ? "other-client" : CLIENT_ID)
                    .withClaim("email", "same@example.test")
                    .withClaim("nonce", "nonce".equals(mode) ? "different-nonce" : code.nonce())
                    .withClaim("at_hash", "access-hash".equals(mode) ? "wrong" : challenge(ACCESS_TOKEN, 16))
                    .withIssuedAt(Date.from(now.minusSeconds(120)))
                    .withExpiresAt(Date.from(now.plusSeconds("expired".equals(mode) ? -60 : 300)))
                    .sign(Algorithm.RSA256(null, key));
            reply(exchange, 200, new JsonObject().put("id_token", token).put("access_token", ACCESS_TOKEN));
        }
    }

    private void calendarAuthorize(HttpExchange exchange) throws IOException {
        try (exchange) {
            var request = OAuthAuthorizationServerApplication.form(exchange.getRequestURI().getRawQuery());
            String state = request.getOrDefault("state", "");
            String nonce = request.getOrDefault("nonce", "");
            String challenge = request.getOrDefault("code_challenge", "");
            String redirect = request.get("redirect_uri");
            String account = request.get("account");
            String hint = request.get("login_hint");
            if (!"GET".equals(exchange.getRequestMethod()) || !CALENDAR_CLIENT_ID.equals(request.get("client_id"))
                    || !"code".equals(request.get("response_type")) || !("openid " + CALENDAR_SCOPE).equals(request.get("scope"))
                    || !"offline".equals(request.get("access_type")) || !"consent select_account".equals(request.get("prompt"))
                    || !"S256".equals(request.get("code_challenge_method")) || redirect == null || state.length() != 43
                    || nonce.length() != 43 || state.equals(nonce) || challenge.length() != 43
                    || !(ADA.equals(hint) || LINUS.equals(hint))
                    || !("ada".equals(account) || "linus".equals(account) || "wrong-audience".equals(account))) {
                reply(exchange, 400, new JsonObject().put("error", "invalid_request"));
                return;
            }
            String code = UUID.randomUUID().toString();
            calendarCodes.put(code, new Code(redirect, nonce, challenge, account));
            exchange.getResponseHeaders().set("Location", redirect + "?code=" + code + "&state=" + state);
            exchange.sendResponseHeaders(302, -1);
        }
    }

    private void calendarToken(HttpExchange exchange) throws IOException {
        try (exchange) {
            var form = OAuthAuthorizationServerApplication.form(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (!"POST".equals(exchange.getRequestMethod()) || !CALENDAR_CLIENT_ID.equals(form.get("client_id"))
                    || !CALENDAR_SECRET.equals(form.get("client_secret"))) {
                reply(exchange, 401, new JsonObject().put("error", "invalid_client"));
                return;
            }
            if ("refresh_token".equals(form.get("grant_type"))) {
                String refresh = form.getOrDefault("refresh_token", "");
                String subject = calendarRefresh.remove(refresh);
                if (subject == null) {
                    reply(exchange, 400, new JsonObject().put("error", "invalid_grant"));
                    return;
                }
                calendarRefreshes.incrementAndGet();
                reply(exchange, 200, calendarTokens(subject, 3600));
                return;
            }
            var code = calendarCodes.remove(form.getOrDefault("code", ""));
            if (code == null || !"authorization_code".equals(form.get("grant_type")) || !code.redirect().equals(form.get("redirect_uri"))
                    || !code.challenge().equals(challenge(form.getOrDefault("code_verifier", "")))) {
                reply(exchange, 400, new JsonObject().put("error", "invalid_grant"));
                return;
            }
            String subject = "linus".equals(code.account()) ? LINUS : ADA;
            JsonObject credentials = calendarTokens(subject, ADA.equals(subject) ? 1 : 3600);
            Instant now = Instant.now();
            String audience = "wrong-audience".equals(code.account()) ? CLIENT_ID : CALENDAR_CLIENT_ID;
            String id = JWT.create().withKeyId(KID).withIssuer(ISSUER).withSubject(subject).withAudience(audience)
                    .withClaim("nonce", code.nonce()).withIssuedAt(Date.from(now)).withExpiresAt(Date.from(now.plusSeconds(300)))
                    .withClaim("at_hash", challenge(credentials.getString("access_token"), 16))
                    .sign(Algorithm.RSA256(null, (RSAPrivateKey) signing.getPrivate()));
            reply(exchange, 200, credentials.put("id_token", id));
        }
    }

    private JsonObject calendarTokens(String subject, int lifetime) {
        String access = UUID.randomUUID().toString();
        String refresh = UUID.randomUUID().toString();
        calendarAccess.put(access, subject);
        calendarRefresh.put(refresh, subject);
        return new JsonObject().put("access_token", access).put("refresh_token", refresh).put("token_type", "Bearer")
                .put("expires_in", lifetime).put("scope", "openid " + CALENDAR_SCOPE);
    }

    private void calendarEvent(HttpExchange exchange) throws IOException {
        try (exchange) {
            String header = exchange.getRequestHeaders().getFirst("Authorization");
            String subject = header != null && header.startsWith("Bearer ") ? calendarAccess.get(header.substring(7)) : null;
            var event = new JsonObject(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (!"POST".equals(exchange.getRequestMethod()) || !EVENTS_PATH.equals(exchange.getRequestURI().getPath()) || subject == null
                    || event.getJsonObject("start") == null || event.getJsonObject("end") == null) {
                reply(exchange, 401, new JsonObject().put("error", "invalid_token"));
                return;
            }
            meetings.put(event.getString("summary"), subject);
            reply(exchange, 200, new JsonObject().put("id", "meeting-" + subject));
        }
    }

    private void calendarRevoke(HttpExchange exchange) throws IOException {
        try (exchange) {
            var form = OAuthAuthorizationServerApplication.form(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String revoked = calendarRefresh.remove(form.getOrDefault("token", ""));
            if (!"POST".equals(exchange.getRequestMethod()) || revoked == null) {
                reply(exchange, 400, new JsonObject().put("error", "invalid_token"));
                return;
            }
            exchange.sendResponseHeaders(200, -1);
        }
    }

    private static String challenge(String verifier) {
        return challenge(verifier, 32);
    }

    private static String challenge(String value, int bytes) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, bytes));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static void reply(HttpExchange exchange, int status, JsonObject json) throws IOException {
        byte[] body = json.encode().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    @Override public void close() {
        releaseExchanges.countDown();
        server.stop(0);
        executor.close();
    }

    private record Code(String redirect, String nonce, String challenge, String account) {}
}
