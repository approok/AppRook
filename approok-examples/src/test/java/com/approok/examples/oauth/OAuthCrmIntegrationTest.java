package com.approok.examples.oauth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.auth.OAuthAuthorizationServerApplication;
import com.approok.auth.OAuthConnectionsApplication;
import com.approok.core.SslConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.security.OAuthAccessTokens;
import com.approok.security.SecureObject;
import com.auth0.jwt.JWT;
import com.approok.web.app.GatewayApplication;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpProxyRoutingException;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;

class OAuthCrmIntegrationTest {
    private static final String HOST = "127.0.0.1";
    @TempDir Path directory;

    @Test
    void configuredClientCredentialsEnforcesReadScopeDirectlyAndThroughGateway() throws Exception {
        String secret = UUID.randomUUID() + ":+";
        withCrm("crm-auth.json", server -> server.getJsonObject("clients").getJsonObject("crm-partner")
                .put("secret", secret), (client, metadata, direct, proxied) -> {
            assertNull(metadata.getString("authorization_endpoint"));
            String tokenEndpoint = metadata.getString("token_endpoint");
            var grant = token(client, tokenEndpoint, secret, "customers.read");
            assertEquals(200, grant.statusCode());
            assertEquals("no-store", grant.headers().firstValue("Cache-Control").orElseThrow());
            JsonObject issued = new JsonObject(grant.body());
            assertEquals("customers.read", issued.getString("scope"));
            String access = issued.getString("access_token");
            assertNotNull(access);
            var decoded = JWT.decode(access);
            assertEquals("crm-partner", decoded.getSubject());
            assertTrue(OAuthAccessTokens.isClientCredentials(decoded));

            var writeGrant = token(client, tokenEndpoint, secret, "customers.write");
            assertEquals(400, writeGrant.statusCode());
            assertEquals("invalid_scope", new JsonObject(writeGrant.body()).getString("error"));
            assertEquals(401, token(client, tokenEndpoint, "incorrect", "customers.read").statusCode());
            assertCrmAccess(client, direct, proxied, access);
        });
    }

    @Test
    void configuredAuthorizationCodeEnforcesUserReadScopeDirectlyAndThroughGateway() throws Exception {
        String password = UUID.randomUUID().toString();
        String callback = "https://localhost:9443/oauth/callback?source=crm";
        withCrm("crm-auth-code.json", server -> {
            server.getJsonObject("userLogin").getJsonObject("users").getJsonObject("ada")
                    .put("passwordVerifier", SecureObject.pbkdf2(password).getValueAsString());
            server.getJsonObject("clients").getJsonObject("crm-browser")
                    .put("redirectUris", new JsonArray().add(callback));
        }, (client, metadata, direct, proxied) -> {
            String issuer = metadata.getString("issuer");
            String authorize = metadata.getString("authorization_endpoint");
            String tokenEndpoint = metadata.getString("token_endpoint");
            assertEquals(issuer + "/oauth2/authorize", authorize);
            assertEquals("S256", metadata.getJsonArray("code_challenge_methods_supported").getString(0));

            String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                    .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
            var parameters = new LinkedHashMap<>(Map.of("response_type", "code", "client_id", "crm-browser",
                    "redirect_uri", callback, "scope", "customers.read", "state", "crm & state",
                    "code_challenge", challenge, "code_challenge_method", "S256"));

            parameters.put("redirect_uri", callback + "&unregistered=1");
            var invalidRedirect = authorization(client, authorize, parameters);
            assertEquals(400, invalidRedirect.statusCode());
            assertTrue(invalidRedirect.headers().firstValue("Location").isEmpty());
            parameters.put("redirect_uri", callback);
            parameters.put("code_challenge_method", "plain");
            assertEquals("invalid_request", callbackParameters(authorization(client, authorize, parameters)).get("error"));
            parameters.put("code_challenge_method", "S256");

            var loginPage = authorization(client, authorize, parameters);
            assertEquals(200, loginPage.statusCode());
            String cookieHeader = loginPage.headers().firstValue("Set-Cookie").orElseThrow();
            assertTrue(cookieHeader.contains("; Secure; HttpOnly; SameSite=Lax"));
            String cookie = cookieHeader.split(";", 2)[0];
            Map<String, String> login = new LinkedHashMap<>(Map.of("flow", flowId(loginPage), "username", "ada",
                    "password", "incorrect"));
            String loginEndpoint = authorize + "/login";
            assertEquals(403, formPost(client, loginEndpoint, login, "https://not-the-issuer.example", cookie).statusCode());
            var wrongPassword = formPost(client, loginEndpoint, login, issuer, cookie);
            assertEquals(401, wrongPassword.statusCode());
            login.put("flow", flowId(wrongPassword));
            login.put("password", password);
            var consentPage = formPost(client, loginEndpoint, login, issuer, cookie);
            assertEquals(200, consentPage.statusCode());
            assertTrue(consentPage.body().contains("customers.read"));
            assertTrue(consentPage.headers().firstValue("Content-Security-Policy").orElseThrow()
                    .contains("form-action 'self' https://localhost:9443;"));
            assertFalse(consentPage.body().contains("customers.write"));
            assertTrue(consentPage.headers().firstValue("Location").isEmpty());

            String consentEndpoint = authorize + "/consent";
            var decision = Map.of("flow", flowId(consentPage), "decision", "approve");
            assertEquals(400, formPost(client, consentEndpoint, decision, issuer, null).statusCode());
            var approved = formPost(client, consentEndpoint, decision, issuer, cookie);
            var redirected = callbackParameters(approved);
            assertEquals("crm", redirected.get("source"));
            assertEquals("crm & state", redirected.get("state"));
            assertEquals(issuer, redirected.get("iss"));
            String code = redirected.get("code");
            assertNotNull(code);
            assertEquals(400, formPost(client, consentEndpoint, decision, issuer, cookie).statusCode());

            Map<String, String> exchange = new LinkedHashMap<>(Map.of("grant_type", "authorization_code",
                    "client_id", "crm-browser", "code", code, "redirect_uri", callback,
                    "code_verifier", verifier + "wrong"));
            assertTokenError(formPost(client, tokenEndpoint, exchange, null, null), "invalid_grant");
            exchange.put("code_verifier", verifier);
            exchange.put("redirect_uri", callback + "&unregistered=1");
            assertTokenError(formPost(client, tokenEndpoint, exchange, null, null), "invalid_grant");
            exchange.put("redirect_uri", callback);
            var token = formPost(client, tokenEndpoint, exchange, null, null);
            assertEquals(200, token.statusCode());
            JsonObject issued = new JsonObject(token.body());
            assertEquals("customers.read", issued.getString("scope"));
            String access = issued.getString("access_token");
            assertNotNull(access);
            assertFalse(OAuthAccessTokens.isClientCredentials(JWT.decode(access)));
            assertEquals("crm-user-ada", JWT.decode(access).getSubject());
            assertEquals("crm-browser", JWT.decode(access).getClaim("client_id").asString());
            assertTokenError(formPost(client, tokenEndpoint, exchange, null, null), "invalid_grant");
            assertCrmAccess(client, direct, proxied, access);

            var secondLogin = authorization(client, authorize, parameters);
            String secondCookie = secondLogin.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
            var secondConsent = formPost(client, loginEndpoint,
                    Map.of("flow", flowId(secondLogin), "username", "ada", "password", password), issuer, secondCookie);
            var denied = callbackParameters(formPost(client, consentEndpoint,
                    Map.of("flow", flowId(secondConsent), "decision", "deny"), issuer, secondCookie));
            assertEquals("access_denied", denied.get("error"));
            assertEquals("crm & state", denied.get("state"));
            assertNull(denied.get("code"));
        });
    }

    @Test
    void eachUserConnectsOwnGoogleCalendarRefreshesAndDisconnects() throws Exception {
        var priorTls = SSLContext.getDefault();
        try (var tls = LoopbackTls.create(); var google = new GoogleCalendarFixture(tls.serverConfig())) {
            SslConfig credentials = tls.serverConfig();
            SSLContext trust = trust(credentials);
            SSLContext.setDefault(trust);

            int issuerPort = freePort();
            int appPort = freePort();
            String issuer = "https://" + HOST + ":" + issuerPort;
            String connections = "https://" + HOST + ":" + appPort + "/oauth/connections/google-calendar";
            JsonObject auth = example("crm-auth-code.json");
            setListener(auth, issuerPort, credentials);
            var server = auth.getJsonObject("oauthAuthorizationServer");
            server.put("issuer", issuer)
                    .put("signingKeyRef", credentials.getKeyStoreFilePath().toString())
                    .put("signingKeyAlias", credentials.getKeyStoreAlias())
                    .put("signingKeyPassword", credentials.getKeyStorePassword());
            String adaPassword = UUID.randomUUID().toString();
            String linusPassword = UUID.randomUUID().toString();
            String serviceSecret = UUID.randomUUID().toString();
            var users = server.getJsonObject("userLogin").getJsonObject("users");
            users.getJsonObject("ada").put("passwordVerifier", SecureObject.pbkdf2(adaPassword).getValueAsString());
            users.put("linus", new JsonObject().put("id", "crm-user-linus")
                    .put("passwordVerifier", SecureObject.pbkdf2(linusPassword).getValueAsString()));
            server.put("scopes", new JsonArray().add("calendar.connect").add("calendar.write"));
            var clients = server.getJsonObject("clients");
            clients.getJsonObject("crm-browser").put("scopes", new JsonArray().add("calendar.connect").add("calendar.write"));
            clients.put("crm-partner", new JsonObject().put("secret", serviceSecret)
                    .put("grantTypes", new JsonArray().add("client_credentials"))
                    .put("scopes", new JsonArray().add("calendar.connect")));

            JsonObject api = example("crm-google-calendar.json");
            setListener(api, appPort, credentials);
            api.getJsonObject("endPointConfig").getJsonObject("httpSecurityConfig")
                    .getJsonObject("oauthResourceServer").put("issuer", issuer);
            Path stored = directory.resolve("calendar-connections.bin");
            byte[] key = new byte[32];
            new java.security.SecureRandom().nextBytes(key);
            var config = api.getJsonObject("application").getJsonObject("oauthConnections");
            config.put("storageFile", stored.toString()).put("storageKey", Base64.getEncoder().encodeToString(key));
            config.getJsonObject("googleCalendar").put("clientId", GoogleCalendarFixture.CLIENT_ID)
                    .put("clientSecret", GoogleCalendarFixture.CLIENT_SECRET).put("redirectUri", connections + "/callback")
                    .put("authorizationUri", google.origin() + "/authorize").put("tokenUri", google.origin() + "/token")
                    .put("revocationUri", google.origin() + "/revoke")
                    .put("calendarEventsUri", google.origin() + GoogleCalendarFixture.EVENTS);
            Path apiPath = writeConfig("crm-google-calendar.json", api);

            try (var authLaunch = new Launch(writeConfig("crm-auth.json", auth));
                    var client = HttpClient.newBuilder().sslContext(trust).proxy(HttpClient.Builder.NO_PROXY)
                            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()) {
                authLaunch.start();
                String ada = calendarUser(client, issuer, "ada", adaPassword);
                String linus = calendarUser(client, issuer, "linus", linusPassword);
                var serviceGrant = token(client, issuer + "/oauth2/token", serviceSecret, "calendar.connect");
                assertEquals(200, serviceGrant.statusCode());
                String service = new JsonObject(serviceGrant.body()).getString("access_token");
                int restartPort;
                try (var apiLaunch = new Launch(apiPath)) {
                    assertInstanceOf(com.approok.auth.OAuthConnectionsApplication.class, apiLaunch.start());
                    assertEquals(401, customers(client, connections + "/authorize", "POST", null).statusCode());
                    assertEquals(403, customers(client, connections + "/authorize", "POST", service).statusCode());
                    var adaFlow = googleConsent(client, connections, ada, "ada");
                    var linusFlow = googleConsent(client, connections, linus, "linus");
                    assertEquals(400, googleCallback(client, adaFlow.callback(), linusFlow.cookie()).statusCode());
                    assertEquals(200, googleCallback(client, adaFlow.callback(), adaFlow.cookie()).statusCode());
                    assertEquals(200, googleCallback(client, linusFlow.callback(), linusFlow.cookie()).statusCode());
                    assertEquals(400, googleCallback(client, adaFlow.callback(), adaFlow.cookie()).statusCode());

                    assertMeeting(client, connections, ada, "Ada planning", "ada-meeting");
                    assertMeeting(client, connections, linus, "Linus planning", "linus-meeting");
                    assertEquals(Map.of("Ada planning", "ada", "Linus planning", "linus"), google.meetings);
                    assertEquals(1, google.refreshes.get());
                    String ciphertext = new String(Files.readAllBytes(stored), StandardCharsets.ISO_8859_1);
                    assertFalse(ciphertext.contains(GoogleCalendarFixture.ADA_ROTATED));
                    assertFalse(ciphertext.contains(GoogleCalendarFixture.LINUS_REFRESH));

                    try {
                        var oversized = assertTimeout(Duration.ofSeconds(5),
                                () -> meeting(client, connections, linus, GoogleCalendarFixture.OVERSIZED_EVENT));
                        assertEquals(502, oversized.statusCode());
                        assertEquals("calendar_provider_error", new JsonObject(oversized.body()).getString("error"));
                        assertEquals(1, google.oversizedResponses.get());
                    } finally {
                        google.finishOversizedResponse.countDown();
                    }

                    google.failNextRevocation.set(true);
                    var disconnected = customers(client, connections, "DELETE", ada);
                    assertEquals(502, disconnected.statusCode());
                    assertEquals("disconnected_local_revocation_failed", new JsonObject(disconnected.body()).getString("error"));
                    assertEquals(List.of(GoogleCalendarFixture.ADA_ROTATED), List.copyOf(google.revocationRequests));
                    assertTrue(google.revoked.isEmpty());
                    assertEquals(409, meeting(client, connections, ada, "Disconnected").statusCode());
                    assertEquals(409, customers(client, connections + "/authorize", "POST", ada).statusCode());
                    restartPort = freePort();
                }
                String restartedConnections = "https://" + HOST + ":" + restartPort + "/oauth/connections/google-calendar";
                setListener(api, restartPort, credentials);
                config.getJsonObject("googleCalendar").put("redirectUri", restartedConnections + "/callback");
                try (var restarted = new Launch(writeConfig("crm-google-calendar-restart.json", api))) {
                    var restored = restarted.start();
                    var foreignEndpoint = new JsonObject(api.getJsonObject("endPointConfig").encode());
                    foreignEndpoint.getJsonObject("httpSecurityConfig").getJsonObject("oauthResourceServer")
                            .put("issuer", google.origin());
                    var rejectedReload = assertThrows(ExecutionException.class, () -> ExampleSupport.<Boolean>await(handler ->
                            restored.runConfiguration(new JsonObject().put("endPointConfiguration", foreignEndpoint), handler)));
                    assertInstanceOf(IllegalArgumentException.class, rejectedReload.getCause());
                    assertMeeting(client, restartedConnections, linus, "Linus after restart", "linus-meeting");
                    assertEquals(409, meeting(client, restartedConnections, ada, "Still disconnected").statusCode());
                    assertEquals(204, customers(client, restartedConnections, "DELETE", ada).statusCode());
                    assertEquals(204, customers(client, restartedConnections, "DELETE", ada).statusCode());
                    assertEquals(List.of(GoogleCalendarFixture.ADA_ROTATED, GoogleCalendarFixture.ADA_ROTATED),
                            List.copyOf(google.revocationRequests));
                    assertEquals(Set.of(GoogleCalendarFixture.ADA_ROTATED), google.revoked.keySet());
                    assertEquals(1, google.refreshes.get());
                }
            }
        } finally {
            SSLContext.setDefault(priorTls);
        }
    }

    @Test
    void stoppingDuringRoutePreparationPreventsBindingAndReleasesTheStore() throws Exception {
        try (var tls = LoopbackTls.create()) {
            Path store = directory.resolve("delayed.bin");
            var app = calendarRuntime(tls.serverConfig(), store);
            var releaseContext = new CountDownLatch(1);
            try {
                var contextBlocked = new CompletableFuture<Void>();
                app.runOnContext(ignored -> {
                    contextBlocked.complete(null);
                    try {
                        releaseContext.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
                contextBlocked.get(5, TimeUnit.SECONDS);
                var initialization = new CompletableFuture<AsyncResult<AppRookApplication>>();
                app.initEndPoint(initialization::complete);
                var prepared = new CompletableFuture<Void>();
                app.runOnWorker(ignored -> prepared.complete(null));
                prepared.get(5, TimeUnit.SECONDS);
                assertTrue(Files.exists(lockFile(store)));

                var stop = new CompletableFuture<AsyncResult<Void>>();
                app.stopApplication(stop::complete);
                assertFalse(stop.isDone());
                releaseContext.countDown();
                assertTrue(initialization.get(5, TimeUnit.SECONDS).failed());
                assertTrue(stop.get(5, TimeUnit.SECONDS).succeeded());
                assertNull(app.webServer());
                assertStoreUnlocked(store);
            } finally {
                releaseContext.countDown();
                ExampleSupport.shutdown(app);
            }
        }
    }

    @Test
    void failedHttpStopPreservesTheFailureAndReleasesTheStore() throws Exception {
        try (var tls = LoopbackTls.create()) {
            Path store = directory.resolve("failed-stop.bin");
            var app = calendarRuntime(tls.serverConfig(), store);
            try {
                ExampleSupport.<AppRookApplication>await(app::initEndPoint);
                var stopFailure = new IllegalStateException("Fixture HTTP stop failure");
                app.webServer().beforeStop(() -> Future.failedFuture(stopFailure));
                var failure = assertThrows(ExecutionException.class, () -> ExampleSupport.<Void>await(app::stopApplication));
                assertEquals(stopFailure, failure.getCause());
                assertStoreUnlocked(store);
            } finally {
                if (app.webServer() != null) app.webServer().beforeStop(Future::succeededFuture);
                stopRuntime(app);
            }
        }
    }

    private static OAuthConnectionsApplication calendarRuntime(SslConfig credentials, Path store) throws Exception {
        var config = example("crm-google-calendar.json");
        setListener(config, 0, credentials);
        var settings = config.getJsonObject("application");
        var connections = settings.getJsonObject("oauthConnections");
        connections.put("storageFile", store.toString()).put("storageKey", Base64.getEncoder().encodeToString(new byte[32]));
        connections.getJsonObject("googleCalendar").put("clientId", GoogleCalendarFixture.CLIENT_ID)
                .put("clientSecret", GoogleCalendarFixture.CLIENT_SECRET);
        var app = new OAuthConnectionsApplication("crm-calendar-lifecycle", ExampleSupport.appRookConfig());
        app.setAppConfig(settings);
        app.setEndPointConfig(Json.decodeValue(config.getJsonObject("endPointConfig").encode(), HttpServerConfig.class));
        return app;
    }

    private static void assertStoreUnlocked(Path store) throws Exception {
        try (var channel = FileChannel.open(lockFile(store), StandardOpenOption.WRITE); var lock = channel.tryLock()) {
            assertNotNull(lock);
        }
    }

    private static Path lockFile(Path store) {
        return store.resolveSibling(store.getFileName() + ".lock");
    }

    private static String calendarUser(HttpClient client, String issuer, String user, String password) throws Exception {
        String authorize = issuer + "/oauth2/authorize";
        String redirect = "https://localhost:9443/oauth/callback";
        String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        var login = authorization(client, authorize, Map.of("response_type", "code", "client_id", "crm-browser",
                "redirect_uri", redirect, "scope", "calendar.connect calendar.write", "state", UUID.randomUUID().toString(),
                "code_challenge", challenge, "code_challenge_method", "S256"));
        assertEquals(200, login.statusCode());
        String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        var consent = formPost(client, authorize + "/login",
                Map.of("flow", flowId(login), "username", user, "password", password), issuer, cookie);
        assertEquals(200, consent.statusCode());
        var approved = formPost(client, authorize + "/consent",
                Map.of("flow", flowId(consent), "decision", "approve"), issuer, cookie);
        String code = callbackParameters(approved).get("code");
        assertNotNull(code);
        var token = formPost(client, issuer + "/oauth2/token", Map.of("grant_type", "authorization_code",
                "client_id", "crm-browser", "code", code, "redirect_uri", redirect, "code_verifier", verifier), null, null);
        assertEquals(200, token.statusCode());
        return new JsonObject(token.body()).getString("access_token");
    }


    private static GoogleConsent googleConsent(HttpClient client, String connections, String bearer, String account)
            throws Exception {
        var response = customers(client, connections + "/authorize", "POST", bearer);
        assertEquals(200, response.statusCode(), response.body());
        String cookie = response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        var url = new JsonObject(response.body()).getString("authorizationUrl");
        var authorize = client.send(HttpRequest.newBuilder(URI.create(url + "&mock_account=" + account)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(302, authorize.statusCode());
        return new GoogleConsent(authorize.headers().firstValue("Location").orElseThrow(), cookie);
    }

    private static HttpResponse<String> googleCallback(HttpClient client, String callback, String cookie)
            throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(callback)).header("Cookie", cookie).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> meeting(HttpClient client, String connections, String bearer, String summary)
            throws Exception {
        var body = new JsonObject().put("summary", summary).put("start", "2027-01-01T12:00:00+03:00")
                .put("end", "2027-01-01T13:00:00+03:00");
        var request = HttpRequest.newBuilder(URI.create(connections + "/events")).timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + bearer).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.encode())).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static void assertMeeting(HttpClient client, String connections, String bearer, String summary, String id)
            throws Exception {
        var response = meeting(client, connections, bearer, summary);
        assertEquals(201, response.statusCode(), response.body());
        assertEquals(id, new JsonObject(response.body()).getString("id"));
    }

    private record GoogleConsent(String callback, String cookie) {}


    private static HttpResponse<String> authorization(HttpClient client, String endpoint, Map<String, String> parameters)
            throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create(endpoint + "?" + encoded(parameters)))
                .timeout(Duration.ofSeconds(5)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> formPost(HttpClient client, String endpoint, Map<String, String> fields,
            String origin, String cookie) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(5))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(encoded(fields)));
        if (origin != null) request.header("Origin", origin);
        if (cookie != null) request.header("Cookie", cookie);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String encoded(Map<String, String> fields) {
        return fields.entrySet().stream().map(field -> URLEncoder.encode(field.getKey(), StandardCharsets.UTF_8) + "="
                + URLEncoder.encode(field.getValue(), StandardCharsets.UTF_8)).collect(Collectors.joining("&"));
    }

    private static Map<String, String> callbackParameters(HttpResponse<String> response) {
        assertEquals(303, response.statusCode());
        URI location = URI.create(response.headers().firstValue("Location").orElseThrow());
        assertEquals("https://localhost:9443/oauth/callback", location.resolve(location.getPath()).toString());
        Map<String, String> fields = new LinkedHashMap<>();
        for (String field : location.getRawQuery().split("&")) {
            String[] pair = field.split("=", 2);
            fields.put(pair[0], URLDecoder.decode(pair[1], StandardCharsets.UTF_8));
        }
        return fields;
    }

    private static String flowId(HttpResponse<String> page) {
        var matcher = Pattern.compile("name=\"flow\" value=\"([A-Za-z0-9_-]+)\"").matcher(page.body());
        assertTrue(matcher.find(), "Expected a browser flow in the HTML form");
        return matcher.group(1);
    }

    private static void assertTokenError(HttpResponse<String> response, String error) {
        assertEquals(400, response.statusCode());
        assertEquals(error, new JsonObject(response.body()).getString("error"));
    }


    private void withCrm(String issuerConfig, Consumer<JsonObject> configureIssuer, CrmCheck check) throws Exception {
        String cluster = "crm-test-" + UUID.randomUUID();
        var previousTls = SSLContext.getDefault();
        try (var tls = LoopbackTls.create()) {
            SslConfig credentials = tls.serverConfig();
            SSLContext trust = trust(credentials);
            // The REST issuer client uses the configured JVM trust anchors.
            SSLContext.setDefault(trust);
            int issuerPort = freePort();
            String issuer = "https://" + HOST + ":" + issuerPort;
            var discoveryEndpoint = new HttpDiscoveryServerConfig().setHost(HOST).setPort(freePort());
            discoveryEndpoint.setWorkerThreads(1);
            String discoveryUrl = "http://" + HOST + ":" + discoveryEndpoint.getPort()
                    + discoveryEndpoint.getRootPath() + "/";
            String apiClusterMember = "crm-api";

            JsonObject auth = example(issuerConfig);
            setListener(auth, issuerPort, credentials);
            JsonObject server = auth.getJsonObject("oauthAuthorizationServer");
            server.put("issuer", issuer)
                    .put("signingKeyRef", credentials.getKeyStoreFilePath().toString())
                    .put("signingKeyAlias", credentials.getKeyStoreAlias())
                    .put("signingKeyPassword", credentials.getKeyStorePassword());
            configureIssuer.accept(server);

            JsonObject api = example("crm-api.json").put("name", apiClusterMember);
            setListener(api, freePort(), credentials);
            api.getJsonObject("endPointConfig").getJsonObject("httpSecurityConfig")
                    .getJsonObject("oauthResourceServer").put("issuer", issuer);
            api.getJsonObject("appRookConfig").put("securityProfile", "Development");
            api.put("clusterConfig", new JsonObject().put("clusterName", cluster)
                    .put("discoverySpiConfig", new JsonObject().put("discoveryType", "HTTP")
                            .put("discoveryServerAddress", discoveryUrl))
                    .put("communicationSpiConfig", new JsonObject().put("localAddress",
                            new JsonObject().put("host", HOST).put("port", freePort()))));

            var discovery = new EventBusApplication("crm-discovery", ExampleSupport.appRookConfig());
            discovery.getAppRookConfig().setSecurityProfile(com.approok.core.app.SecurityProfile.DEVELOPMENT);
            discovery.setClusterConfig(cluster(cluster, new DiscoveryConfig().setHttpDiscoveryServerConfig(discoveryEndpoint)));
            var gateway = new GatewayApplication("crm-gateway", ExampleSupport.appRookConfig());
            gateway.getAppRookConfig().setSecurityProfile(com.approok.core.app.SecurityProfile.DEVELOPMENT);
            gateway.setClusterConfig(cluster(cluster, new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl)));
            int gatewayPort = freePort();
            HttpServerConfig gatewayEndpoint = HttpServerConfig.of(HOST, gatewayPort, "/api");
            gatewayEndpoint.setWorkerThreads(1);
            gatewayEndpoint.setSsl(true);
            gatewayEndpoint.setSslConfiguration(credentials);
            gateway.setEndPointConfig(gatewayEndpoint);
            GatewayConfig gatewayConfig = GatewayConfig.getDefault();
            var proxyClient = new HttpClientConfig();
            tls.configureClient(proxyClient);
            gatewayConfig.setProxyClientConfig(proxyClient);
            gateway.setGatewayConfig(gatewayConfig);

            try (var authLaunch = new Launch(writeConfig("crm-auth.json", auth));
                    var client = HttpClient.newBuilder().sslContext(trust).proxy(HttpClient.Builder.NO_PROXY)
                            .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
                    AutoCloseable stopDiscovery = () -> stopRuntime(discovery);
                    AutoCloseable stopGateway = () -> stopRuntime(gateway)) {
                RestAPIApplication rest;
                // The Gateway must acknowledge REST route withdrawal before either cluster peer stops.
                try (var apiLaunch = new Launch(writeConfig("crm-api.json", api))) {
                    assertInstanceOf(OAuthAuthorizationServerApplication.class, authLaunch.start());
                    ExampleSupport.deploy(discovery);
                    rest = assertInstanceOf(RestAPIApplication.class, apiLaunch.start());
                    ExampleSupport.deploy(gateway);
                    awaitPublishedRoutes(gateway, rest.id());

                    JsonObject metadata = new JsonObject(client.send(HttpRequest.newBuilder(
                            URI.create(issuer + "/.well-known/oauth-authorization-server")).GET().build(),
                            HttpResponse.BodyHandlers.ofString()).body());
                    assertEquals(issuer, metadata.getString("issuer"));
                    String direct = "https://" + HOST + ":" + rest.getEndPointConfig().getPort() + "/customers";
                    check.run(client, metadata, direct, "https://" + HOST + ":" + gatewayPort + "/api/customers");
                }
                assertFalse(rest.webServer().isListening(), "REST listener must close before the Gateway");
                assertTrue(rest.getContextEventLoopGroup().isTerminated(), "CRM REST context must be released");
                assertTrue(rest.getWorkerEventLoopGroup().isTerminated(), "CRM REST workers must be released");
                assertTrue(gateway.webServer().isAcceptingTraffic(), "Gateway must remain available through REST shutdown");
            }
        } finally {
            SSLContext.setDefault(previousTls);
        }
    }

    private static void assertCrmAccess(HttpClient client, String direct, String proxied, String access) throws Exception {
        for (String uri : new String[] {direct, proxied}) {
            var read = customers(client, uri, "GET", access);
            assertEquals(200, read.statusCode(), uri);
            assertEquals("sample-customer", new JsonObject(read.body()).getJsonArray("customers").getString(0));
            var write = customers(client, uri, "POST", access);
            assertEquals(403, write.statusCode(), uri);
            assertEquals("insufficient_scope", new JsonObject(write.body()).getString("error"));
            assertEquals("Bearer error=\"insufficient_scope\"",
                    write.headers().firstValue("WWW-Authenticate").orElseThrow());
            var anonymous = customers(client, uri, "GET", null);
            assertEquals(401, anonymous.statusCode(), uri);
            assertEquals("Bearer", anonymous.headers().firstValue("WWW-Authenticate").orElseThrow());
            var invalid = customers(client, uri, "GET", "not-a-jwt");
            assertEquals(401, invalid.statusCode(), uri);
            assertEquals("invalid_token", new JsonObject(invalid.body()).getString("error"));
        }
    }

    @FunctionalInterface
    private interface CrmCheck {
        void run(HttpClient client, JsonObject metadata, String direct, String proxied) throws Exception;
    }


    private static JsonObject example(String name) throws Exception {
        return ExampleSupport.readConfig("/examples/oauth/" + name, new String[0]);
    }

    private Path writeConfig(String name, JsonObject config) throws Exception {
        return Files.writeString(directory.resolve(name), config.encode());
    }

    private static void setListener(JsonObject config, int port, SslConfig credentials) {
        config.put("appRookConfig", new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1));
        config.getJsonObject("endPointConfig").put("port", port).put("workerThreads", 1)
                .put("sslConfiguration", new JsonObject().put("keyStoreType", credentials.getKeyStoreType())
                        .put("keyStoreFilePath", credentials.getKeyStoreFilePath().toString())
                        .put("keyStorePassword", credentials.getKeyStorePassword()));
    }

    private static SSLContext trust(SslConfig credentials) throws Exception {
        var store = KeyStore.getInstance(credentials.getTrustStoreFilePath().toFile(),
                credentials.getTrustStorePassword().toCharArray());
        var manager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        manager.init(store);
        var context = SSLContext.getInstance("TLS");
        context.init(null, manager.getTrustManagers(), null);
        return context;
    }

    private static int freePort() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            return socket.getLocalPort();
        }
    }

    private static ClusterConfig cluster(String name, DiscoveryConfig discovery) throws Exception {
        return new ClusterConfig(name).setDiscoverySpiConfig(discovery.setDiscoveryType(DiscoveryType.HTTP))
                .setCommunicationSpiConfig(new CommunicationSpiConfig(SocketAddress.inetSocketAddress(freePort(), HOST)));
    }

    private static void awaitPublishedRoutes(GatewayApplication gateway, String serviceId) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        for (String method : new String[] {"GET", "POST"}) {
            boolean found = false;
            while (System.nanoTime() < deadline && !found) {
                try {
                    found = gateway.getRouteTable().candidates(method, "/customers", Set.of()).stream()
                            .anyMatch(candidate -> serviceId.equals(candidate.node().id()));
                } catch (HttpProxyRoutingException pending) {
                    // The subscription may not have delivered the ready catalog yet.
                }
                if (!found) Thread.sleep(25);
            }
            assertTrue(found, "Gateway should discover the " + method + " route");
        }
    }

    private static HttpResponse<String> token(HttpClient client, String endpoint, String secret, String scope)
            throws Exception {
        String credentials = "crm-partner:" + URLEncoder.encode(secret, StandardCharsets.UTF_8);
        var request = HttpRequest.newBuilder(URI.create(endpoint)).timeout(Duration.ofSeconds(5))
                .header("Authorization", "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8)))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials&scope=" + scope)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private static HttpResponse<String> customers(HttpClient client, String uri, String method, String token)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create(uri)).timeout(Duration.ofSeconds(10))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) request.header("Authorization", "Bearer " + token);
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void stopRuntime(WiApplication app) throws Exception {
        try {
            try {
                if (app.cluster() != null && app.cluster().getDiscoverySpi() instanceof HttpDiscoveryV2 discovery
                        && discovery.getHttpServer() != null) {
                    ExampleSupport.await(discovery.getHttpServer().stopGracefully());
                }
            } finally {
                ExampleSupport.<Void>await(app::stopApplication);
            }
        } finally {
            ExampleSupport.shutdown(app);
        }
    }

    private static final class Launch extends AbstractApplication implements AutoCloseable {
        private final ApplicationInitializer initializer;
        private final CompletableFuture<WiApplication> ready = new CompletableFuture<>();

        private Launch(Path file) throws Exception {
            initializer = new ApplicationInitializer(new String[] {"-c", "--f", file.toString()}, this);
        }

        private WiApplication start() throws Exception {
            initializer.init();
            return ready.get(20, TimeUnit.SECONDS);
        }

        @Override public ApplicationInitializer getApplicationInitializer() { return initializer; }

        @Override public void built(WiApplication app) {
            OAuthCrmApp.configureCustomers(app);
            super.built(app);
        }

        @Override public void deployed(WiApplication app) { ready.complete(app); }

        @Override public void onBuildException(Throwable failure) { ready.completeExceptionally(failure); }

        @Override public void stop(Handler<AsyncResult<Void>> handler) { getApplication().stopApplication(handler); }

        @Override public void close() throws Exception {
            if (getApplication() != null) stopRuntime(getApplication());
        }
    }
}
