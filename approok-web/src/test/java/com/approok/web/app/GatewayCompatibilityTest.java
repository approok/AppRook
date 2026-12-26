package com.approok.web.app;

import examples.TestUser;
import com.approok.security.user.UserRepository;
import com.approok.security.SecureObject;
import com.approok.core.json.JsonObject;
import com.approok.core.json.JsonArray;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import com.approok.core.SslConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.tls.JksConfig;
import com.approok.core.type.AuthType;
import com.approok.security.BasicAuthProvider;
import com.approok.web.HttpUtil;
import com.approok.web.config.*;
import com.approok.web.http.ProxyTestSupport;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static com.approok.web.app.RoutingTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayCompatibilityTest {
    private static final String TEST_STORE_PASSWORD = java.util.UUID.randomUUID().toString();

    private static final String BASIC_USER = "gateway-test";
    private static final String BASIC_PASSWORD = java.util.UUID.randomUUID().toString();

    private static UserRepository basicAuthUsers() {
        return new UserRepository() {
            @Override public void initUsers() {
                TestUser user = new TestUser();
                user.setId(BASIC_USER);
                user.setUserName(BASIC_USER);
                user.setPassword(SecureObject.pbkdf2(BASIC_PASSWORD));
                JsonArray permissions = new JsonArray();
                permissions.add(new JsonObject().put("type", "role").put("value", "USER"));
                permissions.add(new JsonObject().put("type", "PATH").put("value", "test1/test/call/t1/t2/g1"));
                user.setPermissions(permissions);
                setUsers(new java.util.ArrayList<>(java.util.List.of(user)));
            }
        };
    }

    @TempDir Path temporary;

    private static void advertise(RoutingTestSupport fixture, GatewayApplication gateway, RestAPIApplication rest) {
        var node = fixture.node(rest.id(), "/shop", rest.getEndPointConfig().getPort());
        gateway.cluster().getNodes().put(node.id(), node);
        assertTrue(gateway.getRouteTable().update(node, node.getComSocket(), rest.getRouteCatalog()));
    }
    private static GatewayApplication gateway(RoutingTestSupport fixture) throws Exception {
        GatewayApplication gateway = fixture.gateway();
        gateway.getEndPointConfig().setPort(ClusterProcessTestSupport.freePort());
        GatewayConfig config = GatewayConfig.getDefault();
        config.setProxyClientConfig(new HttpClientConfig().setMaxConnectionsPerEndpoint(1).setMaxTotalConnections(2));
        gateway.setGatewayConfig(config);
        return gateway;
    }
    private static HttpResponse<String> request(HttpClient client, GatewayApplication gateway, String method, String path, String... headers) throws Exception {
        var builder = java.net.http.HttpRequest.newBuilder(URI.create((gateway.getEndPointConfig().isSsl() ? "https" : "http")
                + "://127.0.0.1:" + gateway.getEndPointConfig().getPort() + "/api/shop" + path))
                .timeout(Duration.ofSeconds(5)).method(method, java.net.http.HttpRequest.BodyPublishers.noBody());
        if (headers.length > 0) builder.headers(headers);
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test void basicAuthenticationAndMiddlewareSurviveProxyingAndRouteSelection() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport(); HttpClient client = HttpClient.newHttpClient()) {
            RestAPIApplication rest = fixture.prepare(new RestAPIApplication("secured", config()), "/shop");
            rest.getEndPointConfig().getHttpSecurityConfig().setAuthType(AuthType.BASIC);
            BasicAuthProvider basic = new BasicAuthProvider(); basic.setContext(rest); basic.setUserRepository(basicAuthUsers());
            rest.setBasicAuthProvider(basic); listen(rest);
            AtomicInteger middleware = new AtomicInteger(), terminal = new AtomicInteger();
            rest.getRouter().route("trace", "/", HttpMethod.GET).middleware().handler(ctx -> {
                middleware.incrementAndGet(); ctx.response().headers().set("X-Middleware", "once"); ctx.next();
            });
            rest.getRouter().route("private", "/private", "role:USER", HttpMethod.GET).handler(ctx -> {
                terminal.incrementAndGet(); HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "secured");
            });
            rest.getRouter().route("admin", "/admin", "role:ADMIN", HttpMethod.GET).handler(ctx -> {
                terminal.incrementAndGet(); HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "admin");
            });
            GatewayApplication gateway = gateway(fixture); advertise(fixture, gateway, rest); listen(gateway);
            assertEquals(401, request(client, gateway, "GET", "/private").statusCode());
            assertEquals(401, request(client, gateway, "GET", "/private", "Authorization", "Basic " + Base64.getEncoder().encodeToString((BASIC_USER + ":invalid").getBytes(StandardCharsets.UTF_8))).statusCode());
            String credentials = "Basic " + Base64.getEncoder().encodeToString((BASIC_USER + ":" + BASIC_PASSWORD).getBytes(StandardCharsets.UTF_8));
            var permitted = request(client, gateway, "GET", "/private", "Authorization", credentials);
            assertEquals(200, permitted.statusCode(), permitted.body()); assertEquals("secured", permitted.body());
            assertEquals("once", permitted.headers().firstValue("X-Middleware").orElseThrow());
            assertEquals(401, request(client, gateway, "GET", "/admin", "Authorization", credentials).statusCode());
            assertEquals(405, request(client, gateway, "POST", "/private", "Authorization", credentials).statusCode());
            assertEquals(404, request(client, gateway, "GET", "/missing", "Authorization", credentials).statusCode());
            assertEquals(1, middleware.get()); assertEquals(1, terminal.get());
        }
    }

    @Test void headResponsesHaveNoWireBodyAndOptionsUsesOnlyItsAdvertisedNode() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport(); HttpClient client = HttpClient.newHttpClient()) {
            RestAPIApplication head = fixture.listeningRest("/shop"), options = fixture.listeningRest("/shop");
            AtomicInteger headCalls = new AtomicInteger(), optionCalls = new AtomicInteger();
            head.getRouter().route(HttpMethod.HEAD, "/probe").handler(ctx -> {
                headCalls.incrementAndGet(); ctx.response().headers().set("X-Target", "head");
                HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "representation");
            });
            head.getRouter().route(HttpMethod.GET, "/get").handler(ctx -> HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "get-body"));
            options.getRouter().route(HttpMethod.OPTIONS, "/probe").handler(ctx -> {
                optionCalls.incrementAndGet(); ctx.response().headers().set("Allow", "OPTIONS");
                HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "options");
            });
            GatewayApplication gateway = gateway(fixture); advertise(fixture, gateway, head); advertise(fixture, gateway, options); listen(gateway);
            for (int i = 0; i < 4; i++) {
                var response = request(client, gateway, "HEAD", "/probe");
                assertEquals(200, response.statusCode()); assertEquals("", response.body());
                assertEquals("14", response.headers().firstValue("Content-Length").orElseThrow());
                assertEquals("head", response.headers().firstValue("X-Target").orElseThrow());
                assertEquals("get-body", request(client, gateway, "GET", "/get").body(), "HEAD must not poison a pooled connection");
                assertEquals("options", request(client, gateway, "OPTIONS", "/probe").body());
            }
            assertEquals(4, headCalls.get()); assertEquals(4, optionCalls.get());
            // Raw wire check: generated errors must also omit a body for HEAD.
            try (Socket socket = new Socket("127.0.0.1", gateway.getEndPointConfig().getPort())) {
                socket.setSoTimeout(5000);
                ProxyTestSupport.send(socket, "HEAD /api/shop/get HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
                assertTrue(ProxyTestSupport.headers(socket).contains("405 Method Not Allowed"));
                assertEquals(0, socket.getInputStream().readAllBytes().length);
            }
        }
    }

    @Test void httpsBothHopsUsesVerifiedCertificatesAndReusesThePool() throws Exception {
        Path store = temporary.resolve("gateway.jks");
        String keytool = Path.of(System.getProperty("java.home"), "bin", System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool").toString();
        Process generate = new ProcessBuilder(keytool, "-genkeypair", "-alias", "gateway-test", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2", "-storetype", "JKS",
                "-keystore", store.toString(), "-storepass", TEST_STORE_PASSWORD, "-keypass", TEST_STORE_PASSWORD, "-noprompt")
                .redirectErrorStream(true).redirectOutput(temporary.resolve("keytool.log").toFile()).start();
        try { assertTrue(generate.waitFor(20, TimeUnit.SECONDS)); assertEquals(0, generate.exitValue()); }
        finally { if (generate.isAlive()) generate.destroyForcibly(); }
        KeyStore trust = KeyStore.getInstance("JKS");
        try (var input = Files.newInputStream(store)) { trust.load(input, TEST_STORE_PASSWORD.toCharArray()); }
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()); trustManagers.init(trust);
        SSLContext ssl = SSLContext.getInstance("TLS"); ssl.init(null, trustManagers.getTrustManagers(), null);
        try (RoutingTestSupport fixture = new RoutingTestSupport(); HttpClient client = HttpClient.newBuilder().sslContext(ssl).build()) {
            RestAPIApplication rest = fixture.prepare(new RestAPIApplication("tls", config()), "/shop");
            secure(rest, store); listen(rest);
            rest.getRouter().route(HttpMethod.GET, "/tls").handler(ctx -> HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "encrypted"));
            GatewayApplication gateway = gateway(fixture); secure(gateway, store);
            gateway.getGatewayConfig().getProxyClientConfig().setTrustAll(false).setHostnameVerification(true)
                    .setTrustStoreConfig(new JksConfig().setKeySotoreFile(store).setPassword(TEST_STORE_PASSWORD));
            advertise(fixture, gateway, rest); listen(gateway);
            for (int i = 0; i < 5; i++) {
                var response = request(client, gateway, "GET", "/tls");
                assertEquals(200, response.statusCode(), response.body()); assertEquals("encrypted", response.body());
                assertTrue(response.sslSession().isPresent());
            }
            var pools = gateway.webServer().getProxyClient().endpointSnapshots();
            assertEquals(1, pools.size());
            var pool = pools.get(0); assertTrue(pool.endpointKey.startsWith("https://")); assertEquals(1, pool.created); assertTrue(pool.hits >= 4);

            // A different trust store must fail verification, without retaining a pool slot.
            Path untrustedStore = temporary.resolve("untrusted.jks");
            KeyStore empty = KeyStore.getInstance("JKS"); empty.load(null, TEST_STORE_PASSWORD.toCharArray());
            try (var output = Files.newOutputStream(untrustedStore)) { empty.store(output, TEST_STORE_PASSWORD.toCharArray()); }
            GatewayApplication untrusted = gateway(fixture);
            untrusted.getGatewayConfig().getProxyClientConfig().setTrustAll(false).setHostnameVerification(true)
                    .setTrustStoreConfig(new JksConfig().setKeySotoreFile(untrustedStore).setPassword(TEST_STORE_PASSWORD));
            advertise(fixture, untrusted, rest); listen(untrusted);
            assertEquals(502, request(client, untrusted, "GET", "/tls").statusCode());
            ProxyTestSupport.await(() -> untrusted.webServer().getProxyClient().endpointSnapshots().stream().allMatch(p -> p.connections == 0));
        }
    }

    @Test void corsPreflightIsHandledBeforeRoutingAndTheConnectionRemainsUsable() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport(); HttpClient client = HttpClient.newHttpClient()) {
            RestAPIApplication rest = fixture.listeningRest("/shop");
            AtomicInteger calls = new AtomicInteger();
            rest.getRouter().route(HttpMethod.GET, "/cors").handler(ctx -> {
                calls.incrementAndGet(); HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "cors");
            });
            GatewayApplication gateway = gateway(fixture);
            gateway.getEndPointConfig().getCorsConfig().allow(true).allowOrigins("https://client.example");
            gateway.getEndPointConfig().getCorsConfig().allowedMethods(new HttpMethod[]{HttpMethod.GET});
            advertise(fixture, gateway, rest); listen(gateway);
            var preflight = request(client, gateway, "OPTIONS", "/cors", "Origin", "https://client.example", "Access-Control-Request-Method", "GET");
            assertEquals(200, preflight.statusCode());
            assertEquals("https://client.example", preflight.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
            assertEquals(0, calls.get());
            var response = request(client, gateway, "GET", "/cors", "Origin", "https://client.example");
            assertEquals("cors", response.body()); assertEquals(1, calls.get());
        }
    }
    private static void secure(AbstractWebApplication app, Path store) {
        app.getEndPointConfig().setSsl(true);
        app.getEndPointConfig().setSslConfiguration(SslConfig.create(store, TEST_STORE_PASSWORD, "JKS", store, TEST_STORE_PASSWORD, "JKS"));
        app.initAttributes(app.getAttributes());
    }

    @Test void clusterStartupFailureDoesNotOpenOrAdvertiseHttpEndpoint() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            for (AbstractWebApplication app : List.of(fixture.prepare(new RestAPIApplication("invalid-rest", config()), "/shop"), fixture.gateway())) {
                ClusterConfig invalid = new ClusterConfig("invalid");
                invalid.getDiscoverySpiConfig().setDiscoveryType(com.approok.core.type.DiscoveryType.HTTP)
                        .setDiscoveryServerAddress("http://127.0.0.1:" + ClusterProcessTestSupport.freePort() + "/dsc")
                        .setReconnectAttempts(0).setConnectTimeout(300);
                invalid.getCommunicationSpiConfig().setLocalAddress(com.approok.core.socket.SocketAddress.inetSocketAddress(ClusterProcessTestSupport.freePort(), "127.0.0.1"));
                invalid.getCommunicationSpiConfig().getServerConfig().setWorkerThreads(1);
                app.setClusterConfig(invalid);
                CompletableFuture<Throwable> outcome = new CompletableFuture<>();
                app.deploy(result -> outcome.complete(result.failed() ? result.cause() : null));
                try {
                    assertNotNull(outcome.get(5, TimeUnit.SECONDS)); assertNull(app.webServer());
                    if (app instanceof RestAPIApplication rest) assertNull(rest.getRouteCatalog());
                } finally { app.cluster().getCommunicationSpi().stop(); }
            }
        }
    }
}
