package com.approok.examples.oauth;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;

import com.approok.core.SslConfig;
import com.approok.core.json.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;

/** In-process HTTPS counterpart for Google's authorization, token, revocation and Calendar APIs. */
final class GoogleCalendarFixture implements AutoCloseable {
    static final String EVENTS = "/calendar/v3/calendars/primary/events";
    static final String CLIENT_ID = "test-google-client";
    static final String CLIENT_SECRET = UUID.randomUUID().toString();
    static final String ADA_REFRESH = "ada.refresh.initial";
    static final String ADA_ROTATED = "ada.refresh.rotated";
    static final String LINUS_REFRESH = "linus.refresh.initial";
    static final String OVERSIZED_EVENT = "Oversized provider response";
    private final HttpsServer server;
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final Map<String, Ticket> codes = new ConcurrentHashMap<>();
    private final Map<String, String> access = new ConcurrentHashMap<>();
    private final Map<String, String> refresh = new ConcurrentHashMap<>();
    final Map<String, String> meetings = new ConcurrentHashMap<>();
    final AtomicInteger refreshes = new AtomicInteger();
    final Map<String, Boolean> revoked = new ConcurrentHashMap<>();
    final AtomicBoolean failNextRevocation = new AtomicBoolean();
    final ConcurrentLinkedQueue<String> revocationRequests = new ConcurrentLinkedQueue<>();
    final CountDownLatch finishOversizedResponse = new CountDownLatch(1);
    final AtomicInteger oversizedResponses = new AtomicInteger();

    GoogleCalendarFixture(SslConfig credentials) throws Exception {
        var keys = KeyStore.getInstance(credentials.getKeyStoreFilePath().toFile(),
                credentials.getKeyStorePassword().toCharArray());
        var manager = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        manager.init(keys, credentials.getKeyStorePassword().toCharArray());
        var tls = SSLContext.getInstance("TLS");
        tls.init(manager.getKeyManagers(), null, null);
        server = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(tls));
        server.setExecutor(executor);
        server.createContext("/authorize", this::authorize);
        server.createContext("/token", this::token);
        server.createContext("/revoke", this::revoke);
        server.createContext(EVENTS, this::event);
        server.start();
    }

    String origin() {
        return "https://127.0.0.1:" + server.getAddress().getPort();
    }

    private void authorize(HttpExchange http) throws IOException {
        try (http) {
            Map<String, String> args = parameters(http.getRequestURI().getRawQuery());
            String account = args.get("mock_account");
            if (!"GET".equals(http.getRequestMethod()) || !("ada".equals(account) || "linus".equals(account))
                    || !CLIENT_ID.equals(args.get("client_id")) || !"code".equals(args.get("response_type"))
                    || !"offline".equals(args.get("access_type")) || !"consent select_account".equals(args.get("prompt"))
                    || !"S256".equals(args.get("code_challenge_method"))
                    || !"https://www.googleapis.com/auth/calendar.events.owned".equals(args.get("scope"))
                    || args.getOrDefault("code_challenge", "").length() != 43 || args.getOrDefault("state", "").isBlank()) {
                error(http);
                return;
            }
            String code = UUID.randomUUID().toString();
            String callback = args.get("redirect_uri");
            codes.put(code, new Ticket(account, args.get("code_challenge"), callback));
            http.getResponseHeaders().set("Location", callback + "?state=" + encode(args.get("state")) + "&code=" + code);
            http.sendResponseHeaders(302, -1);
        }
    }

    private void token(HttpExchange http) throws IOException {
        try (http) {
            var fields = body(http);
            if (!"POST".equals(http.getRequestMethod()) || !CLIENT_ID.equals(fields.get("client_id"))
                    || !CLIENT_SECRET.equals(fields.get("client_secret"))) {
                error(http);
                return;
            }
            if ("authorization_code".equals(fields.get("grant_type"))) {
                Ticket ticket = codes.remove(fields.getOrDefault("code", ""));
                if (ticket == null || !ticket.callback().equals(fields.get("redirect_uri"))
                        || !ticket.challenge().equals(challenge(fields.getOrDefault("code_verifier", "")))) {
                    error(http);
                    return;
                }
                boolean ada = "ada".equals(ticket.account());
                issue(http, ticket.account(), ada ? ADA_REFRESH : LINUS_REFRESH, ada ? 1 : 3600);
            } else if ("refresh_token".equals(fields.get("grant_type"))) {
                String old = fields.getOrDefault("refresh_token", "");
                String account = refresh.remove(old);
                if (account == null) {
                    error(http);
                    return;
                }
                refreshes.incrementAndGet();
                issue(http, account, ADA_REFRESH.equals(old) ? ADA_ROTATED : old, 3600);
            } else {
                error(http);
            }
        }
    }

    private void issue(HttpExchange http, String account, String refreshToken, int expiresIn) throws IOException {
        String token = account + ".access." + UUID.randomUUID();
        access.put(token, account);
        refresh.put(refreshToken, account);
        json(http, 200, new JsonObject().put("access_token", token).put("refresh_token", refreshToken)
                .put("expires_in", expiresIn).put("token_type", "Bearer"));
    }

    private void revoke(HttpExchange http) throws IOException {
        try (http) {
            String token = body(http).getOrDefault("token", "");
            if (!"POST".equals(http.getRequestMethod())) {
                error(http);
                return;
            }
            revocationRequests.add(token);
            if (failNextRevocation.getAndSet(false)) {
                http.sendResponseHeaders(503, -1);
                return;
            }
            if (refresh.remove(token) == null) {
                json(http, 400, new JsonObject().put("error", "invalid_token"));
                return;
            }
            revoked.put(token, true);
            http.sendResponseHeaders(200, -1);
        }
    }

    private void event(HttpExchange http) throws IOException {
        try (http) {
            String auth = http.getRequestHeaders().getFirst("Authorization");
            String user = auth != null && auth.startsWith("Bearer ") ? access.get(auth.substring(7)) : null;
            var event = new JsonObject(new String(http.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (!"POST".equals(http.getRequestMethod()) || !EVENTS.equals(http.getRequestURI().getPath())
                    || user == null || event.getJsonObject("start") == null || event.getJsonObject("end") == null) {
                json(http, 401, new JsonObject().put("error", "invalid_token"));
                return;
            }
            String summary = event.getString("summary");
            if (OVERSIZED_EVENT.equals(summary)) {
                oversizedResponses.incrementAndGet();
                http.sendResponseHeaders(200, 0);
                byte[] chunk = new byte[64 * 1024];
                for (int i = 0; i < 17; i++) http.getResponseBody().write(chunk);
                http.getResponseBody().flush();
                try {
                    finishOversizedResponse.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
                return;
            }
            meetings.put(summary, user);
            json(http, 200, new JsonObject().put("id", user + "-meeting"));
        }
    }

    static Map<String, String> parameters(String raw) {
        var fields = new HashMap<String, String>();
        for (String entry : raw.split("&")) {
            String[] pair = entry.split("=", 2);
            fields.put(URLDecoder.decode(pair[0], StandardCharsets.UTF_8),
                    URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        return fields;
    }

    private static Map<String, String> body(HttpExchange http) throws IOException {
        return parameters(new String(http.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static String challenge(String verifier) {
        try {
            return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        } catch (java.security.NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static void error(HttpExchange http) throws IOException {
        json(http, 400, new JsonObject().put("error", "invalid_grant"));
    }

    private static void json(HttpExchange http, int status, JsonObject body) throws IOException {
        byte[] encoded = body.encode().getBytes(StandardCharsets.UTF_8);
        http.getResponseHeaders().set("Content-Type", "application/json");
        http.sendResponseHeaders(status, encoded.length);
        http.getResponseBody().write(encoded);
    }

    @Override
    public void close() {
        finishOversizedResponse.countDown();
        server.stop(0);
        executor.close();
    }

    private record Ticket(String account, String challenge, String callback) {}
}
