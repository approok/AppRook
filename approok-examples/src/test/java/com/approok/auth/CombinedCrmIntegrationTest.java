package com.approok.auth;

import static com.approok.auth.GoogleOidcCrmIntegrationTest.assertSession;
import static com.approok.auth.GoogleOidcCrmIntegrationTest.begin;
import static com.approok.auth.GoogleOidcCrmIntegrationTest.client;
import static com.approok.auth.GoogleOidcCrmIntegrationTest.configureTls;
import static com.approok.auth.GoogleOidcCrmIntegrationTest.localCrm;
import static com.approok.auth.GoogleOidcCrmIntegrationTest.location;
import static com.approok.auth.GoogleOidcCrmIntegrationTest.stop;
import static com.approok.auth.GoogleOidcCrmIntegrationTest.trust;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.auth.GoogleOidcCrmIntegrationTest.Browser;
import com.approok.auth.GoogleOidcCrmIntegrationTest.Launch;
import com.approok.core.SslConfig;
import com.approok.core.app.AppRookApplication;
import com.approok.core.json.JsonObject;
import com.approok.examples.oauth.OAuthCrmApp;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.security.BasicAuthProvider;
import com.approok.security.SecureObject;
import com.approok.security.user.AbstractUser;
import com.approok.security.user.UserRepository;
import com.approok.web.config.HttpServerConfig;
import com.auth0.jwt.JWT;

class CombinedCrmIntegrationTest {
    private static final String CONNECTION = "/oauth/connections/google-calendar";
    private static final String CALLBACK = "https://localhost:9443/oauth/callback";
    private static final Pattern FLOW = Pattern.compile("name=\"flow\" value=\"([A-Za-z0-9_-]+)\"");
    @TempDir Path directory;

    @Test
    void startsOneConfiguredCrmForAppRookGrantsAndTwoGoogleCalendarSessions() throws Exception {
        SSLContext prior = SSLContext.getDefault();
        try (var tls = LoopbackTls.create(); var google = new GoogleOidcFixture(tls.serverConfig())) {
            SSLContext trust = trust(tls.serverConfig());
            SSLContext.setDefault(trust);
            URI issuer = localCrm();
            String partnerSecret = UUID.randomUUID().toString();
            String adaPassword = UUID.randomUUID().toString();
            try (var auth = new Launch(issuerConfig(tls.serverConfig(), issuer, partnerSecret, adaPassword));
                    var client = client(trust)) {
                assertInstanceOf(OAuthAuthorizationServerApplication.class, auth.start());
                String service = clientCredentials(client, issuer, partnerSecret);
                String delegated = authorizationCode(client, issuer, adaPassword);
                assertEquals("crm-user-ada", JWT.decode(delegated).getSubject());

                URI production = localCrm();
                try (var launch = new Launch(apiConfig("production", tls.serverConfig(), issuer, production))) {
                    assertInstanceOf(OAuthConnectionsApplication.class, launch.start());
                    var anonymous = new Browser(client, production);
                    assertWorkspace(anonymous, production);
                    assertEquals(401, anonymous.get(production.resolve("/oidc/session")).statusCode());
                    assertEquals(401, anonymous.get(production.resolve(CONNECTION + "/status")).statusCode());
                    assertEquals(401, anonymous.request(production.resolve(CONNECTION + "/authorize"),
                            "POST", null, production.toString()).statusCode());
                    assertEquals(200, bearer(client, production.resolve("/customers"), "GET", service).statusCode());
                    assertEquals(0, google.discoveryRequests.get());
                }

                URI crm = localCrm();
                var settings = ExampleSupport.readConfig("/examples/oauth/crm-combined-api.json", new String[] {
                        "-c", "--f", apiConfig("fixture", tls.serverConfig(), issuer, crm).toString() });
                var app = new OAuthConnectionsApplication(settings.getString("name"), ExampleSupport.appRookConfig(),
                        google.discoveryUri(), google.calendarEndpoints());
                app.setAppConfig(settings.getJsonObject("application"));
                app.setEndPointConfig(HttpServerConfig.of(settings.getJsonObject("endPointConfig")));
                OAuthCrmApp.configureCustomers(app);
                try (AutoCloseable runtime = () -> stop(app)) {
                    ExampleSupport.<AppRookApplication>await(app::initEndPoint);
                    for (String token : List.of(service, delegated)) {
                        assertEquals(200, bearer(client, crm.resolve("/customers"), "GET", token).statusCode());
                        assertEquals(403, bearer(client, crm.resolve("/customers"), "POST", token).statusCode());
                        assertEquals(401, bearer(client, crm.resolve(CONNECTION + "/authorize"), "POST", token).statusCode());
                    }
                    exerciseSessions(client, google, crm);
                }
            }
        } finally {
            SSLContext.setDefault(prior);
        }
    }

    @Test
    void signingCapacityLeavesHttpAndContextResponsiveAndPreservesUnadmittedCodes() throws Exception {
        try (var tls = LoopbackTls.create(); var client = client(trust(tls.serverConfig()))) {
            var issuer = localCrm();
            String secret = UUID.randomUUID().toString();
            String password = UUID.randomUUID().toString();
            var signer = new ControlledSigningWorker();
            var app = controlledIssuer(tls.serverConfig(), issuer, secret, password, signer);
            try (AutoCloseable runtime = () -> stop(app)) {
                ExampleSupport.<AppRookApplication>await(app::initEndPoint);
                var exchange = authorizationCodeRequest(client, issuer, password);
                var service = clientCredentialsRequest(issuer, secret).timeout(Duration.ofSeconds(8)).build();

                var busy = signer.blockNext();
                var signing = client.sendAsync(service, HttpResponse.BodyHandlers.ofString());
                try {
                    assertTrue(busy.entered.await(5, TimeUnit.SECONDS));
                    assertError(503, "temporarily_unavailable", send(client, exchange));
                    assertEquals(200, send(client, HttpRequest.newBuilder(issuer.resolve("/oauth2/jwks")).GET()).statusCode());
                    var contextRan = new CountDownLatch(1);
                    app.runOnContext(ignored -> contextRan.countDown());
                    assertTrue(contextRan.await(2, TimeUnit.SECONDS));
                    assertFalse(signing.isDone());
                } finally {
                    busy.release.countDown();
                }
                assertEquals("crm-partner", JWT.decode(accessToken(signing.get(5, TimeUnit.SECONDS))).getSubject());
                assertEquals("crm-user-ada", JWT.decode(accessToken(send(client, exchange))).getSubject());
                assertError(400, "invalid_grant", send(client, exchange));

                var stopping = signer.blockNext();
                var pending = client.sendAsync(service, HttpResponse.BodyHandlers.ofString());
                try {
                    assertTrue(stopping.entered.await(5, TimeUnit.SECONDS));
                    ExampleSupport.<Void>await(app::stopApplication);
                    assertTrue(stopping.interrupted.await(5, TimeUnit.SECONDS));
                    assertTrue(signer.awaitTermination(5, TimeUnit.SECONDS));
                    assertTrue(pending.handle((response, failure) -> {
                        if (response != null) {
                            assertError(503, "temporarily_unavailable", response);
                            return true;
                        }
                        Throwable cause = failure instanceof CompletionException wrapped ? wrapped.getCause() : failure;
                        return cause instanceof IOException && !(cause instanceof HttpTimeoutException);
                    }).get(5, TimeUnit.SECONDS));
                } finally {
                    stopping.release.countDown();
                }
            }
        }
    }

    @Test
    void busyPasswordWorkerReturns503AndTheNextLoginCanRecover() throws Exception {
        try (var tls = LoopbackTls.create(); var client = client(trust(tls.serverConfig()))) {
            var issuer = localCrm();
            var password = UUID.randomUUID().toString();
            var app = controlledIssuer(tls.serverConfig(), issuer, UUID.randomUUID().toString(), password, new ControlledSigningWorker());
            try (AutoCloseable runtime = () -> stop(app)) {
                ExampleSupport.<AppRookApplication>await(app::initEndPoint);
                int workers = Math.max(1, Runtime.getRuntime().availableProcessors() / 2);
                var workersHeld = new CountDownLatch(workers);
                var release = new CompletableFuture<Void>();
                var firstCompletion = new CompletableFuture<Throwable>();
                var held = new AbstractUser() {
                    @Override public SecureObject getPassword() {
                        workersHeld.countDown();
                        release.join();
                        // End the filler task without running a password derivation during queue drain.
                        throw new IllegalStateException("Synthetic lookup finished");
                    }
                };
                held.setUserName("fixture");
                var repo = new UserRepository() {
                    @Override public void initUsers() { setUsers(List.of(held)); }
                };
                repo.initUsers();
                var provider = new BasicAuthProvider();
                provider.setUserRepository(repo);
                var running = submitPasswordVerifications(app, provider, workers, firstCompletion);
                var queued = new CountDownLatch(0);
                try {
                    // Once all workers are held, none can drain the 64-slot queue before the browser login.
                    assertTrue(workersHeld.await(5, TimeUnit.SECONDS), "All password workers must be held before filling the queue");
                    queued = submitPasswordVerifications(app, provider, 65, firstCompletion);
                    // Only the rejected submission can finish while the workers are held.
                    var busyWorker = assertInstanceOf(RejectedExecutionException.class, firstCompletion.get(5, TimeUnit.SECONDS));
                    assertEquals("Password verification temporarily unavailable", busyWorker.getMessage());
                    assertNull(busyWorker.getCause());
                    var login = prepareLogin(client, issuer, password, UUID.randomUUID().toString(), UUID.randomUUID() + "-" + UUID.randomUUID());
                    var busy = send(client, login.request());
                    assertEquals(503, busy.statusCode(), busy.body());
                    assertTrue(busy.body().contains("Authorization temporarily unavailable"));
                } finally {
                    release.complete(null);
                    assertTrue(running.await(5, TimeUnit.SECONDS), "Running password checks did not finish");
                    assertTrue(queued.await(5, TimeUnit.SECONDS), "Queued password checks did not finish");
                }
                var invalid = prepareLogin(client, issuer, "incorrect", UUID.randomUUID().toString(), UUID.randomUUID() + "-" + UUID.randomUUID());
                var denied = send(client, invalid.request());
                assertEquals(401, denied.statusCode(), denied.body());
                assertTrue(denied.body().contains("Sign-in failed."));
                assertEquals("crm-user-ada", JWT.decode(authorizationCode(client, issuer, password)).getSubject());
            }
        }
    }

    private static CountDownLatch submitPasswordVerifications(OAuthAuthorizationServerApplication app, BasicAuthProvider provider,
            int count, CompletableFuture<Throwable> firstCompletion) {
        var finished = new CountDownLatch(count);
        app.runOnContext(ignored -> {
            for (int i = 0; i < count; i++) {
                provider.authenticate("fixture", "fixture", result -> {
                    firstCompletion.complete(result.cause());
                    finished.countDown();
                });
            }
        });
        return finished;
    }

    @Test
    void aPipelinedRequestCannotWriteBeforeAHeldSignature() throws Exception {
        try (var tls = LoopbackTls.create()) {
            var issuer = localCrm();
            String secret = UUID.randomUUID().toString();
            var signer = new ControlledSigningWorker();
            var app = controlledIssuer(tls.serverConfig(), issuer, secret, UUID.randomUUID().toString(), signer);
            app.getEndPointConfig().setHandle100ContinueAutomatically(true);
            try (AutoCloseable runtime = () -> stop(app)) {
                ExampleSupport.<AppRookApplication>await(app::initEndPoint);
                var trust = trust(tls.serverConfig());
                try (var socket = (SSLSocket) trust.getSocketFactory().createSocket(issuer.getHost(), issuer.getPort())) {
                    socket.setSoTimeout(5_000);
                    var input = new BufferedInputStream(socket.getInputStream());
                    var output = socket.getOutputStream();
                    String host = "Host: " + issuer.getAuthority() + "\r\n";
                    String keys = "GET /oauth2/jwks HTTP/1.1\r\n" + host + "\r\n";
                    for (int i = 0; i < 2; i++) {
                        writeHttp(output, keys);
                        readSuccessfulHttpResponse(input);
                    }

                    String authorization = clientCredentialsRequest(issuer, secret).build().headers()
                            .firstValue("Authorization").orElseThrow();
                    String form = "grant_type=client_credentials&scope=customers.read";
                    var held = signer.blockNext();
                    try {
                        writeHttp(output, "POST /oauth2/token HTTP/1.1\r\n" + host + "Authorization: " + authorization
                                + "\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: " + form.length()
                                + "\r\n\r\n" + form);
                        assertTrue(held.entered.await(5, TimeUnit.SECONDS));
                        writeHttp(output, "POST /oauth2/token HTTP/1.1\r\n" + host
                                + "Expect: 100-continue\r\nContent-Length: 1\r\n\r\n");
                        assertEquals(-1, input.read(), "The second request must produce no HTTP response bytes");
                    } finally {
                        held.release.countDown();
                    }
                }
            }
        }
    }

    private OAuthAuthorizationServerApplication controlledIssuer(SslConfig tls, URI issuer, String secret, String password,
            ControlledSigningWorker signer) throws Exception {
        var config = new JsonObject(Files.readString(issuerConfig(tls, issuer, secret, password)));
        var app = new OAuthAuthorizationServerApplication(config.getString("name"), ExampleSupport.appRookConfig(), signer);
        app.setEndPointConfig(HttpServerConfig.of(config.getJsonObject("endPointConfig")));
        app.setOAuthAuthorizationServerConfig(config.getJsonObject("oauthAuthorizationServer"));
        return app;
    }

    private static void writeHttp(OutputStream output, String request) throws IOException {
        output.write(request.getBytes(StandardCharsets.US_ASCII));
        output.flush();
    }

    private static void readSuccessfulHttpResponse(InputStream input) throws IOException {
        assertEquals("HTTP/1.1 200 OK", readHttpLine(input));
        int length = -1;
        for (String header = readHttpLine(input); !header.isEmpty(); header = readHttpLine(input)) {
            if (header.regionMatches(true, 0, "content-length:", 0, 15)) {
                length = Integer.parseInt(header.substring(15).trim());
            }
        }
        assertTrue(length > 0);
        assertEquals(length, input.readNBytes(length).length);
    }

    private static String readHttpLine(InputStream input) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int next = input.read(); next != -1; next = input.read()) {
            if (next == '\n') return line.toString().stripTrailing();
            line.append((char) next);
        }
        throw new EOFException("HTTP response ended before the header line");
    }

    private static final class ControlledSigningWorker extends ThreadPoolExecutor {
        private final AtomicReference<SigningBlock> next = new AtomicReference<>();

        ControlledSigningWorker() {
            super(1, 1, 0, TimeUnit.SECONDS, new SynchronousQueue<>(), Thread.ofPlatform().daemon().factory());
        }

        SigningBlock blockNext() {
            var block = new SigningBlock();
            assertTrue(next.compareAndSet(null, block));
            return block;
        }

        @Override
        protected void beforeExecute(Thread thread, Runnable task) {
            var block = next.getAndSet(null);
            if (block == null) return;
            block.entered.countDown();
            try {
                block.release.await();
            } catch (InterruptedException stopped) {
                block.interrupted.countDown();
                thread.interrupt();
            }
        }
    }

    private static final class SigningBlock {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final CountDownLatch interrupted = new CountDownLatch(1);
    }

    @Test
    void workspaceReturnPathStaysInsideTheConfiguredListener() {
        var endpoint = new HttpServerConfig();
        endpoint.setRootPath("/api");
        assertEquals("/api/crm", BrowserReturn.path(endpoint, "/crm"));
        for (String path : List.of("https://other.example/crm", "//other.example/crm", "/../crm", "/%2fother", "/crm?next=/elsewhere")) {
            assertThrows(IllegalArgumentException.class, () -> BrowserReturn.path(endpoint, path));
        }
    }

    private static void assertWorkspace(Browser browser, URI crm) throws Exception {
        var page = browser.get(crm.resolve("/crm"));
        assertEquals(200, page.statusCode());
        assertTrue(page.body().contains("Google ile giriş"));
        assertTrue(page.body().contains("Toplantı oluştur"));
        assertTrue(page.headers().firstValue("Content-Security-Policy").orElseThrow().contains("frame-ancestors 'none'"));
        assertEquals("/crm", location(browser.get(crm.resolve("/crm/"))));
        var script = browser.get(crm.resolve("/crm.js"));
        assertEquals(200, script.statusCode());
        assertTrue(script.headers().firstValue("Content-Type").orElseThrow().startsWith("text/javascript"));
        assertEquals(200, browser.get(crm.resolve("/crm.css")).statusCode());
    }

    private static void exerciseSessions(HttpClient client, GoogleOidcFixture google, URI crm) throws Exception {
        var ada = new Browser(client, crm);
        var linus = new Browser(client, crm);
        URI session = crm.resolve("/oidc/session");
        URI authorize = crm.resolve(CONNECTION + "/authorize");
        assertWorkspaceReturn("login=connected", ada.get(begin(ada, crm, "ada")));
        assertWorkspaceReturn("login=connected", linus.get(begin(linus, crm, "linus")));
        assertSession(ada, session, "crm-user-ada");
        assertSession(linus, session, "crm-user-linus");
        assertCalendarStatus(ada, crm, "disconnected");
        assertCalendarStatus(linus, crm, "disconnected");
        assertEquals(401, ada.get(crm.resolve("/customers")).statusCode());
        assertError(403, "invalid_origin", ada.request(authorize, "POST", null, "https://other.example"));
        assertError(403, "invalid_origin", ada.request(authorize, "POST", null, null));

        assertWorkspaceReturn("calendar=calendar_account_mismatch", ada.get(calendarConsent(ada, crm, "linus", GoogleOidcFixture.ADA)));
        assertWorkspaceReturn("calendar=invalid_calendar_identity", ada.get(calendarConsent(ada, crm, "wrong-audience", GoogleOidcFixture.ADA)));
        assertError(409, "connection_required", meeting(ada, crm, "Rejected before link"));

        URI previous = calendarConsent(ada, crm, "ada", GoogleOidcFixture.ADA);
        assertWorkspaceReturn("login=connected", ada.get(begin(ada, crm, "ada")));
        assertWorkspaceReturn("calendar=invalid_authorization_state", ada.get(previous));
        URI adaCallback = calendarConsent(ada, crm, "ada", GoogleOidcFixture.ADA);
        URI linusCallback = calendarConsent(linus, crm, "linus", GoogleOidcFixture.LINUS);
        assertWorkspaceReturn("calendar=invalid_authorization_state", linus.get(adaCallback));
        assertWorkspaceReturn("calendar=connected", ada.get(adaCallback));
        assertCalendarStatus(ada, crm, "connected");
        assertCalendarStatus(linus, crm, "disconnected");
        assertWorkspaceReturn("calendar=invalid_authorization_state", ada.get(adaCallback));
        assertError(409, "connection_required", meeting(linus, crm, "Linus before link"));
        assertWorkspaceReturn("calendar=connected", linus.get(linusCallback));

        assertMeeting(ada, crm, "Ada planning", GoogleOidcFixture.ADA);
        assertMeeting(linus, crm, "Linus planning", GoogleOidcFixture.LINUS);
        assertEquals(Map.of("Ada planning", GoogleOidcFixture.ADA, "Linus planning", GoogleOidcFixture.LINUS), google.meetings);
        assertEquals(1, google.calendarRefreshes.get());
        assertSession(ada, session, "crm-user-ada");
        assertSession(linus, session, "crm-user-linus");

        assertError(403, "invalid_origin", ada.request(crm.resolve(CONNECTION), "DELETE", null, "https://other.example"));
        assertEquals(204, ada.request(crm.resolve(CONNECTION), "DELETE", null, crm.toString()).statusCode());
        assertCalendarStatus(ada, crm, "disconnected");
        assertCalendarStatus(linus, crm, "connected");
        assertError(409, "connection_required", meeting(ada, crm, "Ada disconnected"));
        assertMeeting(linus, crm, "Linus follow-up", GoogleOidcFixture.LINUS);
    }

    private static void assertWorkspaceReturn(String outcome, HttpResponse<String> response) {
        assertEquals(303, response.statusCode());
        assertEquals("/crm?" + outcome, location(response));
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
    }

    private static void assertCalendarStatus(Browser browser, URI crm, String expected) throws Exception {
        var response = browser.get(crm.resolve(CONNECTION + "/status"));
        assertEquals(200, response.statusCode());
        assertEquals(expected, new JsonObject(response.body()).getString("status"));
    }

    private static URI calendarConsent(Browser browser, URI crm, String account, String expectedHint) throws Exception {
        var started = browser.request(crm.resolve(CONNECTION + "/authorize"), "POST", null, crm.toString());
        assertEquals(200, started.statusCode(), started.body());
        String url = new JsonObject(started.body()).getString("authorizationUrl");
        assertEquals(expectedHint, OAuthAuthorizationServerApplication.form(URI.create(url).getRawQuery()).get("login_hint"));
        var consent = browser.get(URI.create(url + "&account=" + account));
        assertEquals(302, consent.statusCode(), consent.body());
        return URI.create(location(consent));
    }

    private static HttpResponse<String> meeting(Browser browser, URI crm, String summary) throws Exception {
        var event = new JsonObject().put("summary", summary).put("start", "2027-01-15T10:00:00+03:00")
                .put("end", "2027-01-15T10:30:00+03:00");
        return browser.request(crm.resolve(CONNECTION + "/events"), "POST", event, crm.toString());
    }

    private static void assertMeeting(Browser browser, URI crm, String summary, String googleSubject) throws Exception {
        var response = meeting(browser, crm, summary);
        assertEquals(201, response.statusCode(), response.body());
        assertEquals("meeting-" + googleSubject, new JsonObject(response.body()).getString("id"));
    }

    private static void assertError(int status, String error, HttpResponse<String> response) {
        assertEquals(status, response.statusCode(), response.body());
        assertEquals(error, new JsonObject(response.body()).getString("error"));
    }

    private Path issuerConfig(SslConfig tls, URI issuer, String partnerSecret, String adaPassword) throws Exception {
        var config = config("crm-combined-auth.json");
        configureTls(config, tls, issuer);
        var auth = config.getJsonObject("oauthAuthorizationServer").put("issuer", issuer.toString())
                .put("signingKeyRef", tls.getKeyStoreFilePath().toString()).put("signingKeyAlias", tls.getKeyStoreAlias())
                .put("signingKeyPassword", tls.getKeyStorePassword());
        auth.getJsonObject("clients").getJsonObject("crm-partner").put("secret", partnerSecret);
        var users = auth.getJsonObject("userLogin").getJsonObject("users");
        users.getJsonObject("ada").put("passwordVerifier", SecureObject.pbkdf2(adaPassword).getValueAsString());
        users.getJsonObject("linus").put("passwordVerifier", SecureObject.pbkdf2(UUID.randomUUID().toString()).getValueAsString());
        return Files.writeString(directory.resolve("crm-combined-auth.json"), config.encode());
    }

    private Path apiConfig(String name, SslConfig tls, URI issuer, URI crm) throws Exception {
        var config = config("crm-combined-api.json");
        configureTls(config, tls, crm);
        config.getJsonObject("endPointConfig").getJsonObject("httpSecurityConfig").getJsonObject("oauthResourceServer")
                .put("issuer", issuer.toString());
        var application = config.getJsonObject("application");
        application.getJsonObject("oidcLogin").getJsonObject("google")
                .put("clientId", GoogleOidcFixture.CLIENT_ID).put("clientSecret", GoogleOidcFixture.CLIENT_SECRET)
                .put("redirectUri", crm.resolve("/oidc/callback/google").toString())
                .put("users", new JsonObject().put("crm-user-ada", GoogleOidcFixture.ADA).put("crm-user-linus", GoogleOidcFixture.LINUS));
        var connections = application.getJsonObject("oauthConnections");
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        connections.put("storageFile", directory.resolve(name + "-calendar.bin").toString())
                .put("storageKey", Base64.getEncoder().encodeToString(key));
        connections.getJsonObject("googleCalendar").put("clientId", GoogleOidcFixture.CALENDAR_CLIENT_ID)
                .put("clientSecret", GoogleOidcFixture.CALENDAR_SECRET).put("redirectUri", crm.resolve(CONNECTION + "/callback").toString());
        return Files.writeString(directory.resolve(name + "-crm-combined-api.json"), config.encode());
    }

    private static JsonObject config(String name) throws Exception {
        return ExampleSupport.readConfig("/examples/oauth/" + name, new String[0]);
    }

    private static String clientCredentials(HttpClient client, URI issuer, String secret) throws Exception {
        return accessToken(send(client, clientCredentialsRequest(issuer, secret)));
    }

    private static HttpRequest.Builder clientCredentialsRequest(URI issuer, String secret) {
        String basic = Base64.getEncoder().encodeToString(("crm-partner:" + secret).getBytes(StandardCharsets.UTF_8));
        return form(issuer.resolve("/oauth2/token"), Map.of("grant_type", "client_credentials", "scope", "customers.read"))
                .header("Authorization", "Basic " + basic);
    }

    private static String authorizationCode(HttpClient client, URI issuer, String password) throws Exception {
        return accessToken(send(client, authorizationCodeRequest(client, issuer, password)));
    }

    private static HttpRequest.Builder authorizationCodeRequest(HttpClient client, URI issuer, String password) throws Exception {
        String state = UUID.randomUUID().toString();
        String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();
        var login = prepareLogin(client, issuer, password, state, verifier);
        var consent = send(client, login.request());
        assertEquals(200, consent.statusCode());
        var approved = send(client, form(issuer.resolve("/oauth2/authorize/consent"), Map.of("flow", flow(consent), "decision", "approve"))
                .header("Origin", issuer.toString()).header("Cookie", login.cookie()));
        assertEquals(303, approved.statusCode());
        var callback = OAuthAuthorizationServerApplication.form(URI.create(location(approved)).getRawQuery());
        assertEquals(state, callback.get("state"));
        assertEquals(issuer.toString(), callback.get("iss"));
        return form(issuer.resolve("/oauth2/token"), Map.of("grant_type", "authorization_code",
                "client_id", "crm-browser", "code", callback.get("code"), "redirect_uri", CALLBACK, "code_verifier", verifier));
    }

    private record BrowserLogin(String cookie, HttpRequest.Builder request) {}

    private static BrowserLogin prepareLogin(HttpClient client, URI issuer, String password, String state, String verifier) throws Exception {
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
        String query = GoogleCalendarClient.form(Map.of("response_type", "code", "client_id", "crm-browser", "redirect_uri", CALLBACK,
                "scope", "customers.read", "state", state, "code_challenge", challenge, "code_challenge_method", "S256"));
        var login = send(client, HttpRequest.newBuilder(issuer.resolve("/oauth2/authorize?" + query)).GET());
        assertEquals(200, login.statusCode());
        String cookie = login.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
        var request = form(issuer.resolve("/oauth2/authorize/login"),
                Map.of("flow", flow(login), "username", "ada", "password", password))
                .header("Origin", issuer.toString()).header("Cookie", cookie);
        return new BrowserLogin(cookie, request);
    }

    private static String flow(HttpResponse<String> page) {
        var match = FLOW.matcher(page.body());
        assertTrue(match.find());
        return match.group(1);
    }

    private static String accessToken(HttpResponse<String> response) {
        assertEquals(200, response.statusCode());
        String token = new JsonObject(response.body()).getString("access_token");
        assertNotNull(token);
        return token;
    }

    private static HttpResponse<String> bearer(HttpClient client, URI uri, String method, String token) throws Exception {
        return send(client, HttpRequest.newBuilder(uri).method(method, HttpRequest.BodyPublishers.noBody())
                .header("Authorization", "Bearer " + token));
    }

    private static HttpRequest.Builder form(URI uri, Map<String, String> fields) {
        return HttpRequest.newBuilder(uri).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(GoogleCalendarClient.form(fields)));
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest.Builder request) throws Exception {
        return client.send(request.timeout(Duration.ofSeconds(5)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
