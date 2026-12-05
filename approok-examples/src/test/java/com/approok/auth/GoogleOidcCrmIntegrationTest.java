package com.approok.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.app.AbstractApplication;
import com.approok.app.ApplicationInitializer;
import com.approok.core.SslConfig;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.examples.oauth.OAuthCrmApp;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.web.config.HttpServerConfig;

class GoogleOidcCrmIntegrationTest {
    @TempDir Path directory;

    @Test
    void mapsVerifiedGoogleSubjectsToSeparateCrmBrowserSessions() throws Exception {
        SSLContext prior = SSLContext.getDefault();
        try (var tls = LoopbackTls.create(); var google = new GoogleOidcFixture(tls.serverConfig())) {
            SSLContext trust = trust(tls.serverConfig());
            SSLContext.setDefault(trust);
            URI crm = localCrm();
            var app = fixtureRuntime(tls.serverConfig(), google, crm);
            try (AutoCloseable runtime = () -> stop(app); var client = client(trust)) {
                ExampleSupport.<AppRookApplication>await(app::initEndPoint);
                URI session = crm.resolve("/oidc/session");
                var ada = new Browser(client, crm);
                var linus = new Browser(client, crm);
                assertEquals(401, ada.get(session).statusCode());

                URI adaCallback = begin(ada, crm, "ada");
                URI linusCallback = begin(linus, crm, "linus");
                assertEquals(400, linus.get(adaCallback).statusCode());
                assertEquals(0, google.exchanges.get());
                assertEquals(crm.resolve("/oidc/callback/google").getPath(), adaCallback.getPath());
                assertLogin(ada, adaCallback);
                assertLogin(linus, linusCallback);
                assertEquals(2, google.exchanges.get());
                assertEquals(1, google.keyRequests.get());
                assertSession(ada, session, "crm-user-ada");
                assertSession(linus, session, "crm-user-linus");
                assertNotEquals(ada.sessionCookie(), linus.sessionCookie());
                assertEquals(400, ada.get(adaCallback).statusCode());
                assertEquals(2, google.exchanges.get());
                assertEquals(401, ada.get(crm.resolve("/customers")).statusCode());

                for (String invalid : List.of("signature", "issuer", "audience", "nonce", "expired", "azp", "access-hash", "unknown")) {
                    var rejected = new Browser(client, crm);
                    var response = rejected.get(begin(rejected, crm, invalid));
                    assertEquals("unknown".equals(invalid) ? 403 : 401, response.statusCode(), invalid);
                    assertEquals(401, rejected.get(session).statusCode(), invalid);
                }

                var previous = new Browser(client, crm);
                previous.cookies.put("__Host-approok-oidc-session", ada.sessionCookie());
                google.rotated.set(true);
                assertLogin(ada, begin(ada, crm, "rotated"));
                assertEquals(2, google.keyRequests.get());
                assertNotEquals(previous.sessionCookie(), ada.sessionCookie());
                assertEquals(401, previous.get(session).statusCode());
                assertSession(ada, session, "crm-user-ada");
                assertSession(linus, session, "crm-user-linus");
            }
        } finally {
            SSLContext.setDefault(prior);
        }
    }

    @Test
    void productionJsonEnablesLoginAndRejectsAnAlternateDiscoveryWithoutContactingIt() throws Exception {
        try (var tls = LoopbackTls.create(); var google = new GoogleOidcFixture(tls.serverConfig());
                var client = client(trust(tls.serverConfig()))) {
            URI production = localCrm();
            var enabled = configuration(tls.serverConfig(), production);
            try (var launch = new Launch(write("production-oidc.json", enabled))) {
                assertInstanceOf(OAuthConnectionsApplication.class, launch.start());
                var response = new Browser(client, production).get(production.resolve("/oidc/session"));
                assertEquals(401, response.statusCode());
                assertEquals("session_required", new JsonObject(response.body()).getString("error"));
            }

            URI alternate = localCrm();
            var rejected = configuration(tls.serverConfig(), alternate);
            providerConfig(rejected).put("discoveryUri", google.discoveryUri().toString());
            try (var launch = new Launch(write("untrusted-oidc.json", rejected))) {
                var error = assertThrows(ExecutionException.class, launch::start);
                assertInstanceOf(IllegalArgumentException.class, error.getCause());
                assertEquals("Google OIDC discovery URI is fixed", error.getCause().getMessage());
                assertEquals(0, google.discoveryRequests.get());
                assertEquals(0, google.exchanges.get());
            }
        }
    }

    @Test
    void rejectsExcessTokenExchangesAndRestoresCapacityAfterTheProviderCompletes() throws Exception {
        SSLContext prior = SSLContext.getDefault();
        try (var tls = LoopbackTls.create(); var google = new GoogleOidcFixture(tls.serverConfig())) {
            SSLContext trust = trust(tls.serverConfig());
            SSLContext.setDefault(trust);
            URI crm = localCrm();
            var app = fixtureRuntime(tls.serverConfig(), google, crm);
            try (AutoCloseable runtime = () -> stop(app); var client = client(trust);
                    var threads = Executors.newVirtualThreadPerTaskExecutor()) {
                ExampleSupport.<AppRookApplication>await(app::initEndPoint);
                var callbacks = new ArrayList<Future<HttpResponse<String>>>();
                try {
                    for (int i = 0; i < GoogleOidcLogin.MAX_EXCHANGES; i++) {
                        var browser = new Browser(client, crm);
                        URI callback = begin(browser, crm, "slow");
                        callbacks.add(threads.submit(() -> browser.get(callback)));
                    }
                    assertTrue(google.slowExchanges.await(5, TimeUnit.SECONDS));
                    var rejected = new Browser(client, crm);
                    URI callback = begin(rejected, crm, "ada");
                    var busy = assertTimeout(Duration.ofSeconds(2), () -> rejected.get(callback));
                    assertEquals(503, busy.statusCode());
                    assertEquals("login_busy", new JsonObject(busy.body()).getString("error"));
                    assertEquals(400, rejected.get(callback).statusCode());
                    assertEquals(GoogleOidcLogin.MAX_EXCHANGES, google.exchanges.get());
                } finally {
                    google.releaseExchanges.countDown();
                }
                for (var callback : callbacks) assertEquals(303, callback.get(5, TimeUnit.SECONDS).statusCode());
                var recovered = new Browser(client, crm);
                assertLogin(recovered, begin(recovered, crm, "ada"));
                assertSession(recovered, crm.resolve("/oidc/session"), "crm-user-ada");
                assertEquals(GoogleOidcLogin.MAX_EXCHANGES + 1, google.exchanges.get());
            }
        } finally {
            SSLContext.setDefault(prior);
        }
    }

    static URI begin(Browser browser, URI crm, String account) throws Exception {
        var start = browser.get(crm.resolve("/oidc/login/google"));
        assertEquals(303, start.statusCode());
        assertCookie(start, "__Host-approok-oidc-flow");
        var authorize = browser.get(URI.create(location(start) + "&account=" + account));
        assertEquals(302, authorize.statusCode());
        return URI.create(location(authorize));
    }

    static void assertLogin(Browser browser, URI callback) throws Exception {
        var response = browser.get(callback);
        assertEquals(303, response.statusCode(), response.body());
        assertEquals("/oidc/session", location(response));
        assertCookie(response, "__Host-approok-oidc-session");
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
    }

    static void assertSession(Browser browser, URI endpoint, String id) throws Exception {
        var response = browser.get(endpoint);
        assertEquals(200, response.statusCode());
        var session = new JsonObject(response.body());
        assertEquals(id, session.getString("userId"));
        assertEquals(1, session.size());
    }

    private static void assertCookie(HttpResponse<?> response, String cookieName) {
        var cookie = response.headers().allValues("Set-Cookie").stream().filter(v -> v.startsWith(cookieName + "="))
                .findFirst().orElseThrow();
        assertTrue(cookie.contains("; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age="));
        assertFalse(cookie.contains("; Domain="));
    }

    static String location(HttpResponse<?> response) { return response.headers().firstValue("Location").orElseThrow(); }

    private static JsonObject configuration(SslConfig credentials, URI crm) throws Exception {
        var config = ExampleSupport.readConfig("/examples/oauth/crm-google-oidc.json", new String[0]);
        configureTls(config, credentials, crm);
        providerConfig(config).put("clientId", GoogleOidcFixture.CLIENT_ID)
                .put("clientSecret", GoogleOidcFixture.CLIENT_SECRET).put("redirectUri", crm.resolve("/oidc/callback/google").toString())
                .put("users", new JsonObject().put("crm-user-ada", GoogleOidcFixture.ADA).put("crm-user-linus", GoogleOidcFixture.LINUS));
        return config;
    }

    static void configureTls(JsonObject config, SslConfig credentials, URI crm) {
        config.put("appRookConfig", new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1));
        config.getJsonObject("endPointConfig").put("port", crm.getPort()).put("workerThreads", 1)
                .put("sslConfiguration", new JsonObject().put("keyStoreType", credentials.getKeyStoreType())
                        .put("keyStoreFilePath", credentials.getKeyStoreFilePath().toString())
                        .put("keyStorePassword", credentials.getKeyStorePassword()));
    }

    private static JsonObject providerConfig(JsonObject config) {
        return config.getJsonObject("application").getJsonObject("oidcLogin").getJsonObject("google");
    }

    private OAuthConnectionsApplication fixtureRuntime(SslConfig credentials, GoogleOidcFixture google, URI crm) throws Exception {
        var file = write("fixture-oidc.json", configuration(credentials, crm));
        var config = ExampleSupport.readConfig("/examples/oauth/crm-google-oidc.json", new String[] {"-c", "--f", file.toString()});
        var app = new OAuthConnectionsApplication(config.getString("name"), ExampleSupport.appRookConfig(), google.discoveryUri());
        app.setAppConfig(config.getJsonObject("application"));
        app.setEndPointConfig(HttpServerConfig.of(config.getJsonObject("endPointConfig")));
        app.setControllers(List.of(new OAuthCrmApp.Customers()));
        return app;
    }

    private Path write(String name, JsonObject config) throws Exception {
        return Files.writeString(directory.resolve(name), config.encode());
    }

    static URI localCrm() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return URI.create("https://127.0.0.1:" + socket.getLocalPort());
        }
    }

    static HttpClient client(SSLContext trust) {
        return HttpClient.newBuilder().sslContext(trust).proxy(HttpClient.Builder.NO_PROXY)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    }

    static void stop(WiApplication app) throws Exception {
        try {
            ExampleSupport.<Void>await(app::stopApplication);
        } finally {
            ExampleSupport.shutdown(app);
        }
    }

    static SSLContext trust(SslConfig credentials) throws Exception {
        var store = KeyStore.getInstance(credentials.getTrustStoreFilePath().toFile(), credentials.getTrustStorePassword().toCharArray());
        var managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        managers.init(store);
        var ssl = SSLContext.getInstance("TLS");
        ssl.init(null, managers.getTrustManagers(), null);
        return ssl;
    }

    static final class Browser {
        private final HttpClient client;
        private final URI crm;
        private final Map<String, String> cookies = new HashMap<>();

        Browser(HttpClient client, URI crm) { this.client = client; this.crm = crm; }

        String sessionCookie() { return cookies.get("__Host-approok-oidc-session"); }

        HttpResponse<String> get(URI uri) throws Exception {
            return request(uri, "GET", null, null);
        }

        HttpResponse<String> request(URI uri, String method, JsonObject body, String origin) throws Exception {
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).method(method, body == null
                    ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.encode()));
            if (body != null) request.header("Content-Type", "application/json");
            if (origin != null) request.header("Origin", origin);
            boolean app = crm.getRawAuthority().equals(uri.getRawAuthority());
            if (app && !cookies.isEmpty()) {
                request.header("Cookie", String.join("; ", cookies.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toList()));
            }
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            if (app) response.headers().allValues("Set-Cookie").forEach(value -> {
                String[] cookie = value.split(";", 2)[0].split("=", 2);
                if (cookie[1].isEmpty()) cookies.remove(cookie[0]);
                else cookies.put(cookie[0], cookie[1]);
            });
            return response;
        }
    }

    static final class Launch extends AbstractApplication implements AutoCloseable {
        private final ApplicationInitializer initializer;
        private final CompletableFuture<WiApplication> ready = new CompletableFuture<>();

        Launch(Path config) throws Exception {
            initializer = new ApplicationInitializer(new String[] {"-c", "--f", config.toString()}, this);
        }

        WiApplication start() throws Exception {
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
            if (getApplication() != null) GoogleOidcCrmIntegrationTest.stop(getApplication());
        }
    }
}
