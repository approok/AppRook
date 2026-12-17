package com.approok.web.app;

import com.approok.core.json.JsonObject;
import com.approok.web.HttpUtil;
import com.approok.web.config.CorsConfig;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.ProxyTestSupport;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.lang.reflect.InvocationTargetException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static com.approok.web.app.RoutingTestSupport.listen;
import static com.approok.web.app.RoutingTestSupport.route;
import static org.junit.jupiter.api.Assertions.*;

class CorsContractIntegrationTest {
    private static final String UI = "https://ui.example.test";
    private static final String ADMIN = "https://admin.example.test:8443";
    private static final String OTHER = "https://other.example.test";
    private static final String ALLOW_ORIGIN = "Access-Control-Allow-Origin";
    private static final String ALLOW_CREDENTIALS = "Access-Control-Allow-Credentials";
    private static final String EXPOSE_HEADERS = "Access-Control-Expose-Headers";
    private static final List<String> UPSTREAM_CORS_FIELDS = List.of(ALLOW_ORIGIN, ALLOW_CREDENTIALS,
            EXPOSE_HEADERS, "Access-Control-Allow-Methods", "Access-Control-Allow-Headers", "Access-Control-Max-Age");

    @Test
    void explicitlyConfiguredJavaAndJsonSinglesStillWork() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var java = startRest(fixture, config -> config.setCorsConfig(single(UI)
                    .allowCredentials(false).allowAdditionalNullOrigin(false)), new AtomicInteger());
            var json = startRest(fixture, config -> config.setCorsConfig(jsonPolicy("""
                    {"allow":true,"origins":"https://ui.example.test","allowCredentials":false,
                     "allowAdditionalNullOrigin":false,"allowedMethods":["GET"]}
                    """)), new AtomicInteger());
            for (RestAPIApplication rest : List.of(java, json)) {
                assertAllowed(request(client, rest, "/shop/cors", "GET", UI), UI, false);
                assertAllowed(request(client, rest, "/shop/cors", "OPTIONS", UI), UI, false);
                assertNoPermission(request(client, rest, "/shop/cors", "GET", OTHER));
            }
        }
    }

    @Test
    void javaListUsesExactOriginsAndKeepsCallerMutationsOutOfThePolicy() throws Exception {
        var origins = new ArrayList<>(List.of(UI, ADMIN));
        var policy = new CorsConfig().allow(true);
        String singleValue = policy.allowOrigins();
        allowList(policy, origins);
        assertEquals(singleValue, policy.allowOrigins(), "list selection should not change the single field");
        origins.set(0, OTHER);
        methods(policy);
        assertOriginList(c -> {
            c.setCorsConfig(policy);
            c.allowCrosOrigin();
        });
    }

    @Test
    void jsonListUsesExactSchemeHostAndPort() throws Exception {
        var policy = assertDoesNotThrow(() -> jsonPolicy("""
                {"allow":true,"origins":["https://ui.example.test","https://admin.example.test:8443"],
                 "allowedMethods":["GET"]}
                """), "the listener must read the JSON origin array");
        assertOriginList(c -> c.setCorsConfig(policy));
    }

    private static void assertOriginList(Consumer<HttpServerConfig> configure) throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var rest = startRest(fixture, configure, new AtomicInteger());
            for (String method : List.of("GET", "OPTIONS")) {
                assertAllowed(request(client, rest, "/shop/cors", method, UI), UI, false);
                assertAllowed(request(client, rest, "/shop/cors", method, ADMIN), ADMIN, false);
                for (String origin : List.of("http://ui.example.test", "https://ui.example.test:8443",
                        "https://admin.example.test", OTHER)) {
                    assertNoPermission(request(client, rest, "/shop/cors", method, origin));
                }
            }
        }
    }

    @Test
    void defaultsDisabledLegacyAndMissingOrEmptyListsYieldNoPermission() {
        assertAll(
                () -> assertUnconfiguredDoesNotAllow(c -> {}),
                () -> assertUnconfiguredDoesNotAllow(c -> c.setCorsConfig(new CorsConfig().allowOrigins("*").allow(false))),
                () -> assertUnconfiguredDoesNotAllow(c -> c.setCorsConfig(new CorsConfig().allow(true))),
                () -> assertUnconfiguredDoesNotAllow(HttpServerConfig::allowCrosOrigin),
                () -> assertUnconfiguredDoesNotAllow(c -> c.setCorsConfig(jsonPolicy("""
                        {"allow":true,"origins":null}
                        """))),
                () -> assertUnconfiguredDoesNotAllow(c -> c.setCorsConfig(jsonPolicy("""
                        {"allow":true,"origins":[]}
                        """))));
    }

    @Test
    void invalidEnabledPoliciesAreRejectedBeforeBindingAndNormalListenerStillStarts() throws Exception {
        assertAll(
                () -> assertInvalid(c -> c.setCorsConfig(single("*"))),
                () -> assertInvalid(c -> c.setCorsConfig(single(""))),
                () -> assertInvalid(c -> c.setCorsConfig(single("null"))),
                () -> assertInvalid(c -> c.setCorsConfig(single(UI + "/page"))),
                () -> assertInvalid(c -> c.setCorsConfig(single(UI + "?view=home"))),
                () -> assertInvalid(c -> c.setCorsConfig(single(UI + "#top"))),
                () -> assertInvalid(c -> c.setCorsConfig(single("https://visitor@ui.example.test"))),
                () -> assertInvalid(c -> c.setCorsConfig(single("ftp://ui.example.test"))),
                () -> assertInvalid(c -> c.setCorsConfig(single(UI).allowAdditionalNullOrigin(true))),
                () -> assertInvalid(c -> c.setCorsConfig(jsonPolicy("""
                        {"allow":true,"origins":12}
                        """))),
                () -> assertInvalid(c -> c.setCorsConfig(jsonPolicy("""
                        {"allow":true,"origins":["https://ui.example.test",12]}
                        """))),
                () -> assertInvalid(c -> c.setCorsConfig(allowList(single(UI), List.of(ADMIN)))));
        assertUnconfiguredDoesNotAllow(c -> {});
    }

    @Test
    void gatewayRejectsInvalidEnabledOriginsBeforeBinding() {
        assertAll(
                () -> assertGatewayRejectsInvalidOrigin("*"),
                () -> assertGatewayRejectsInvalidOrigin(UI + "/page"),
                () -> assertGatewayValidatesBeforeAttemptingAnOccupiedPort("*"),
                () -> assertGatewayValidatesBeforeAttemptingAnOccupiedPort(UI + "/page"));
    }

    private static void assertGatewayRejectsInvalidOrigin(String origin) throws Exception {
        int port = ClusterProcessTestSupport.freePort();
        var address = new InetSocketAddress("127.0.0.1", port);
        try (var fixture = new RoutingTestSupport()) {
            assertGatewayConfigurationError(fixture, port, origin);
            try (var socket = new Socket()) {
                assertThrows(ConnectException.class, () -> socket.connect(address, 1000),
                        "invalid CORS must leave the listener unopened");
            }

            var valid = fixture.gateway();
            valid.getEndPointConfig().setPort(port);
            listen(valid);
            try (var socket = new Socket()) {
                socket.connect(address, 1000);
            }
        }
    }

    private static void assertGatewayValidatesBeforeAttemptingAnOccupiedPort(String origin) throws Exception {
        try (var fixture = new RoutingTestSupport(); var occupied = new ServerSocket()) {
            occupied.bind(new InetSocketAddress("127.0.0.1", 0));
            assertGatewayConfigurationError(fixture, occupied.getLocalPort(), origin);
        }
    }

    private static void assertGatewayConfigurationError(RoutingTestSupport fixture, int port, String origin) {
        var gateway = fixture.gateway();
        gateway.getEndPointConfig().setPort(port);
        var failure = assertThrows(Exception.class, () -> {
            gateway.getEndPointConfig().setCorsConfig(single(origin));
            listen(gateway);
        }, "an enabled invalid origin must fail startup");

        boolean configurationError = false;
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            assertFalse(cause instanceof BindException || cause instanceof TimeoutException,
                    () -> "CORS validation must happen before bind: " + failure);
            String reason = String.valueOf(cause.getMessage()).toLowerCase(Locale.ROOT);
            configurationError |= cause instanceof IllegalArgumentException
                    || reason.contains("cors") || reason.contains("origin");
        }
        assertTrue(configurationError, () -> "expected a CORS configuration error: " + failure);
    }

    @Test
    void oldEnableMethodPreservesTheSingleOrigin() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var rest = startRest(fixture, c -> {
                var policy = single(UI).allow(false);
                c.setCorsConfig(policy);
                c.allowCrosOrigin();
                assertEquals(UI, c.getCorsConfig().allowOrigins());
            }, new AtomicInteger());
            assertAllowed(request(client, rest, "/shop/cors", "GET", UI), UI, false);
            assertNoPermission(request(client, rest, "/shop/cors", "GET", OTHER));
        }
    }

    @Test
    void explicitDefaultPortMatchesTheEquivalentConfiguredOrigin() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var rest = startRest(fixture, c -> c.setCorsConfig(single(UI).allowCredentials(false)),
                    new AtomicInteger());
            var explicitPort = UI + ":443";
            for (String method : List.of("GET", "OPTIONS")) {
                var response = request(client, rest, "/shop/cors", method, explicitPort);
                var value = response.headers().firstValue(ALLOW_ORIGIN).orElse("");
                assertTrue(List.of(UI, explicitPort).contains(value), "equivalent port must receive permission");
                assertAllowed(response, value, false);
            }
        }
    }

    @Test
    void credentialsAreExplicitAndOpaqueOriginsStayDisallowed() {
        assertAll(
                () -> assertCredentials(single(UI), false),
                () -> assertCredentials(single(UI).allowCredentials(false), false),
                () -> assertCredentials(single(UI).allowCredentials(true), true));
    }

    @Test
    void gatewayUsesItsOwnPolicyAndPreservesTheNormalRequestOrigin() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var calls = new AtomicInteger();
            var rest = startRest(fixture, c -> c.setCorsConfig(single(ADMIN).allowCredentials(true)), calls);
            var gateway = startGateway(fixture, rest, single(UI));
            assertAllowed(request(client, gateway, "/api/shop/cors", "OPTIONS", UI), UI, false);
            assertEquals(0, calls.get());
            var allowed = request(client, gateway, "/api/shop/cors", "GET", UI);
            assertAllowed(allowed, UI, false);
            assertEquals(UI, allowed.headers().firstValue("X-Seen-Origin").orElseThrow());
            assertEquals("cors-fixture", allowed.body());
            assertEquals(1, calls.get());
            var otherPreflight = request(client, gateway, "/api/shop/cors", "OPTIONS", ADMIN);
            assertNoPermission(otherPreflight);
            assertEquals(1, calls.get());
            var other = request(client, gateway, "/api/shop/cors", "GET", ADMIN);
            assertEquals(200, other.statusCode());
            assertEquals(ADMIN, other.headers().firstValue("X-Seen-Origin").orElseThrow());
            assertNoPermission(other);
            assertEquals(2, calls.get());
            assertAllowed(request(client, rest, "/shop/cors", "GET", ADMIN), ADMIN, true);
        }
    }

    @Test
    void closedGatewayDoesNotCarryTheUpstreamPermission() throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var calls = new AtomicInteger();
            var rest = startRest(fixture, c -> c.setCorsConfig(single(ADMIN).allowCredentials(true)), calls);
            var gateway = startGateway(fixture, rest, new CorsConfig());
            var response = request(client, gateway, "/api/shop/cors", "GET", ADMIN);
            assertEquals(200, response.statusCode());
            assertEquals("cors-fixture", response.body());
            assertEquals(1, calls.get());
            assertNoPermission(response);
        }
    }

    @Test
    void gatewayPreflightAndNormalRequestCanShareOneConnection() throws Exception {
        try (var fixture = new RoutingTestSupport()) {
            var calls = new AtomicInteger();
            var rest = startRest(fixture, c -> {}, calls);
            var gateway = startGateway(fixture, rest, single(UI).allowCredentials(false));
            try (var client = new Socket("127.0.0.1", gateway.getEndPointConfig().getPort())) {
                client.setSoTimeout(5000);
                ProxyTestSupport.send(client, "OPTIONS /api/shop/cors HTTP/1.1\r\nHost: localhost\r\nOrigin: "
                        + UI + "\r\nAccess-Control-Request-Method: GET\r\n\r\n");
                String preflight = ProxyTestSupport.headers(client);
                assertTrue(preflight.startsWith("HTTP/1.1 2"), preflight);
                assertTrue(preflight.toLowerCase(Locale.ROOT).contains("access-control-allow-origin: " + UI), preflight);
                assertEquals(0, calls.get());
                ProxyTestSupport.send(client, "GET /api/shop/cors HTTP/1.1\r\nHost: localhost\r\nOrigin: "
                        + UI + "\r\nConnection: close\r\n\r\n");
                String response = ProxyTestSupport.headers(client);
                assertTrue(response.startsWith("HTTP/1.1 200"), response);
                assertTrue(response.toLowerCase(Locale.ROOT).contains("access-control-allow-origin: " + UI), response);
                assertEquals(1, calls.get());
            }
        }
    }

    @Test
    void gatewayFiltersSyntheticUpstreamHeadersAndTrailersInEveryPolicyState() {
        assertAll(
                () -> assertStreamingOwnership(single(UI), UI, List.of(UI)),
                () -> assertStreamingOwnership(single(UI), OTHER, List.of()),
                () -> assertStreamingOwnership(new CorsConfig(), UI, List.of()));
    }

    private static void assertStreamingOwnership(CorsConfig policy, String requestOrigin,
            List<String> permittedOrigins) throws Exception {
        try (var upstream = new ProxyTestSupport(new HttpClientConfig());
                var fixture = new RoutingTestSupport()) {
            var gateway = fixture.gateway();
            gateway.getEndPointConfig().setPort(ClusterProcessTestSupport.freePort());
            gateway.setGatewayConfig(GatewayConfig.getDefault());
            gateway.getEndPointConfig().setCorsConfig(policy);
            fixture.advertise(gateway, "cors-stream-fixture", upstream.endpoint.getPort(), route("GET", "/shop/cors"));
            listen(gateway);
            try (var socket = new Socket("127.0.0.1", gateway.getEndPointConfig().getPort())) {
                socket.setSoTimeout(5000);
                ProxyTestSupport.send(socket, "GET /api/shop/cors HTTP/1.1\r\nHost: localhost\r\nOrigin: "
                        + requestOrigin + "\r\nConnection: close\r\n\r\n");
                var target = upstream.request();
                var headers = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
                io.netty.handler.codec.http.HttpUtil.setTransferEncodingChunked(headers, true);
                addUpstreamCorsMetadata(headers.headers());
                headers.headers().set("Trailer", "X-Checksum, " + String.join(", ", UPSTREAM_CORS_FIELDS));
                target.writeAndFlush(headers);
                var tail = new DefaultLastHttpContent(Unpooled.copiedBuffer("fixture", StandardCharsets.US_ASCII));
                addUpstreamCorsMetadata(tail.trailingHeaders());
                tail.trailingHeaders().set("X-Checksum", "test");
                target.writeAndFlush(tail);

                var response = ProxyTestSupport.headers(socket);
                var body = new String(socket.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
                assertAll(
                        () -> assertTrue(response.startsWith("HTTP/1.1 200"), response),
                        () -> assertTrue(body.contains("fixture")),
                        () -> assertEquals(List.of("test"), fieldValues(body, "X-Checksum")),
                        () -> assertAll(UPSTREAM_CORS_FIELDS.stream().flatMap(field -> {
                            List<String> permitted = field.equals(ALLOW_ORIGIN) ? permittedOrigins : List.of();
                            return Stream.<Executable>of(
                                    () -> assertEquals(permitted, fieldValues(response, field),
                                            "Gateway response header " + field),
                                    () -> assertEquals(List.of(), fieldValues(body, field),
                                            "Gateway response trailer " + field));
                        })));
            }
        }
    }

    private static void addUpstreamCorsMetadata(HttpHeaders fields) {
        fields.set(ALLOW_ORIGIN, ADMIN)
                .set(ALLOW_CREDENTIALS, "true")
                .set(EXPOSE_HEADERS, "X-Checksum")
                .set("Access-Control-Allow-Methods", "PUT")
                .set("Access-Control-Allow-Headers", "X-Checksum")
                .set("Access-Control-Max-Age", "123");
    }

    private static List<String> fieldValues(String wireSection, String name) {
        String prefix = name + ":";
        return wireSection.lines()
                .filter(line -> line.regionMatches(true, 0, prefix, 0, prefix.length()))
                .map(line -> line.substring(prefix.length()).strip())
                .toList();
    }

    private static void assertCredentials(CorsConfig policy, boolean expected) throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var rest = startRest(fixture, c -> c.setCorsConfig(policy), new AtomicInteger());
            for (String method : List.of("GET", "OPTIONS")) {
                assertAllowed(request(client, rest, "/shop/cors", method, UI), UI, expected);
                assertNoPermission(request(client, rest, "/shop/cors", method, OTHER));
                assertNoPermission(request(client, rest, "/shop/cors", method, "null"));
            }
        }
    }

    private static void assertUnconfiguredDoesNotAllow(Consumer<HttpServerConfig> configure) throws Exception {
        try (var fixture = new RoutingTestSupport(); var client = client()) {
            var rest = startRest(fixture, configure, new AtomicInteger());
            for (String method : List.of("GET", "OPTIONS")) {
                assertNoPermission(request(client, rest, "/shop/cors", method, UI));
            }
        }
    }

    private static void assertInvalid(Consumer<HttpServerConfig> configure) throws Exception {
        try (var fixture = new RoutingTestSupport()) {
            var rest = fixture.rest("/shop");
            Exception failure = assertThrows(Exception.class, () -> {
                configure.accept(rest.getEndPointConfig());
                listen(rest);
            });
            assertFalse(failure instanceof TimeoutException, "invalid config must report an error without timing out");
            assertEquals(0, rest.getEndPointConfig().getPort(), "invalid config must fail before binding a port");
        }
    }

    private static RestAPIApplication startRest(RoutingTestSupport fixture, Consumer<HttpServerConfig> configure,
            AtomicInteger calls) throws Exception {
        var rest = fixture.rest("/shop");
        configure.accept(rest.getEndPointConfig());
        listen(rest);
        rest.getRouter().route(HttpMethod.GET, "/cors").handler(context -> {
            calls.incrementAndGet();
            String origin = context.request().getHeader("Origin");
            if (origin != null) context.response().headers().set("X-Seen-Origin", origin);
            HttpUtil.endResponse(context.response(), HttpResponseStatus.OK, "cors-fixture");
        });
        return rest;
    }

    private static GatewayApplication startGateway(RoutingTestSupport fixture, RestAPIApplication rest,
            CorsConfig policy) throws Exception {
        var gateway = fixture.gateway();
        gateway.getEndPointConfig().setPort(ClusterProcessTestSupport.freePort());
        gateway.setGatewayConfig(GatewayConfig.getDefault());
        gateway.getEndPointConfig().setCorsConfig(policy);
        fixture.advertise(gateway, rest.id(), rest.getEndPointConfig().getPort(), route("GET", "/shop/cors"));
        listen(gateway);
        return gateway;
    }

    private static CorsConfig single(String origin) {
        return methods(new CorsConfig().allow(true).allowOrigins(origin));
    }

    private static CorsConfig methods(CorsConfig policy) {
        policy.allowedMethods(new HttpMethod[]{HttpMethod.GET});
        return policy;
    }

    private static CorsConfig jsonPolicy(String json) {
        return HttpServerConfig.of(new JsonObject().put("corsConfig", new JsonObject(json))).getCorsConfig();
    }

    private static CorsConfig allowList(CorsConfig policy, List<String> origins) {
        var method = assertDoesNotThrow(() -> CorsConfig.class.getMethod("allowOriginList", List.class),
                "expected the public Java origin-list configuration entry point");
        try {
            assertSame(policy, method.invoke(policy, origins));
            return policy;
        } catch (InvocationTargetException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw new AssertionError("Could not apply the Java origin list", failure.getCause());
        } catch (IllegalAccessException failure) {
            throw new AssertionError("The Java origin-list setter must be public", failure);
        }
    }

    private static HttpClient client() {
        return HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build();
    }

    private static HttpResponse<String> request(HttpClient client, AbstractWebApplication server, String path,
            String method, String origin) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + server.getEndPointConfig().getPort() + path)).timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody()).header("Origin", origin);
        if ("OPTIONS".equals(method)) request.header("Access-Control-Request-Method", "GET");
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static void assertAllowed(HttpResponse<?> response, String origin, boolean credentials) {
        assertTrue(response.statusCode() >= 200 && response.statusCode() < 300);
        assertEquals(List.of(origin), response.headers().allValues(ALLOW_ORIGIN));
        assertEquals(credentials ? List.of("true") : List.of(), response.headers().allValues(ALLOW_CREDENTIALS));
        assertTrue(response.headers().allValues("Vary").stream().flatMap(v -> Arrays.stream(v.split(",")))
                .map(String::strip).anyMatch("Origin"::equalsIgnoreCase), "response must vary by Origin");
    }

    private static void assertNoPermission(HttpResponse<?> response) {
        assertAll(
                () -> assertTrue(response.headers().allValues(ALLOW_ORIGIN).isEmpty(), "unexpected origin permission"),
                () -> assertTrue(response.headers().allValues(ALLOW_CREDENTIALS).isEmpty(), "unexpected credentials permission"),
                () -> assertTrue(response.headers().allValues(EXPOSE_HEADERS).isEmpty(), "unexpected upstream CORS metadata"));
    }
}
