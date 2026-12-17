package com.approok.web.app;

import com.approok.web.HttpUtil;
import com.approok.web.config.CorsConfig;
import com.approok.web.config.GatewayConfig;
import com.approok.web.http.ProxyTestSupport;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.approok.web.app.RoutingTestSupport.listen;
import static com.approok.web.app.RoutingTestSupport.route;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CorsReviewRegressionTest {
    private static final String FIRST_ORIGIN = "https://ui.example.test";
    private static final String SECOND_ORIGIN = "https://admin.example.test";
    private static final String ALLOW_ORIGIN = "Access-Control-Allow-Origin";
    private static final String ALLOW_CREDENTIALS = "Access-Control-Allow-Credentials";

    @Test
    void directRestAllowsEquivalentIpv6OriginsOnNormalRequestsAndPreflights() throws Exception {
        var configuredOrigin = "https://[2001:0db8:0000:0000:0000:0000:0000:002a]:443";
        var browserOrigin = "https://[2001:db8::2a]";
        try (var fixture = new RoutingTestSupport();
                var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                        .version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(5)).build()) {
            var rest = fixture.rest("/shop");
            rest.getEndPointConfig().setCorsConfig(policy().allowOrigins(configuredOrigin));
            listen(rest);
            addRoute(rest, new AtomicInteger());

            assertAll(
                    () -> assertRestAllows(client, rest, "GET", configuredOrigin),
                    () -> assertRestAllows(client, rest, "OPTIONS", configuredOrigin),
                    () -> assertRestAllows(client, rest, "GET", browserOrigin),
                    () -> assertRestAllows(client, rest, "OPTIONS", browserOrigin),
                    () -> assertRestDeniesPermission(client, rest, "GET", "https://[2001:db8::2b]"),
                    () -> assertRestDeniesPermission(client, rest, "OPTIONS", "https://[2001:db8::2b]"),
                    () -> assertRestDeniesPermission(client, rest, "GET", browserOrigin + ":8443"),
                    () -> assertRestDeniesPermission(client, rest, "OPTIONS", browserOrigin + ":8443"));
        }
    }

    @Test
    void sequentialGatewayRequestsOnOneConnectionKeepTheirOwnOrigin() throws Exception {
        try (var fixture = new RoutingTestSupport()) {
            var calls = new AtomicInteger();
            var rest = fixture.listeningRest("/shop");
            addRoute(rest, calls);

            var gateway = fixture.gateway();
            gateway.getEndPointConfig().setPort(ClusterProcessTestSupport.freePort());
            gateway.setGatewayConfig(GatewayConfig.getDefault());
            gateway.getEndPointConfig().setCorsConfig(policy().allowOriginList(List.of(FIRST_ORIGIN, SECOND_ORIGIN)));
            fixture.advertise(gateway, rest.id(), rest.getEndPointConfig().getPort(), route("GET", "/shop/cors"));
            listen(gateway);

            try (var socket = new Socket("127.0.0.1", gateway.getEndPointConfig().getPort())) {
                socket.setSoTimeout(5000);
                assertGatewayResponse(socket, "GET", FIRST_ORIGIN, "origin-1");
                assertEquals(1, calls.get());
                assertGatewayResponse(socket, "OPTIONS", SECOND_ORIGIN, "");
                assertEquals(1, calls.get(), "preflight is answered by the Gateway");
                assertGatewayResponse(socket, "GET", FIRST_ORIGIN, "origin-2");
                assertEquals(2, calls.get());
            }
        }
    }

    private static CorsConfig policy() {
        var policy = new CorsConfig().allow(true).allowCredentials(false);
        policy.allowedMethods(new HttpMethod[]{HttpMethod.GET});
        return policy;
    }

    private static void addRoute(RestAPIApplication rest, AtomicInteger calls) {
        rest.getRouter().route(HttpMethod.GET, "/cors").handler(ctx -> {
            int call = calls.incrementAndGet();
            HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "origin-" + call);
        });
    }

    private static HttpResponse<Void> restRequest(HttpClient client, RestAPIApplication rest, String method,
            String origin) throws Exception {
        var target = URI.create("http://127.0.0.1:" + rest.getEndPointConfig().getPort() + "/shop/cors");
        var request = HttpRequest.newBuilder(target).timeout(Duration.ofSeconds(5))
                .method(method, HttpRequest.BodyPublishers.noBody()).header("Origin", origin);
        if ("OPTIONS".equals(method)) request.header("Access-Control-Request-Method", "GET");
        return client.send(request.build(), HttpResponse.BodyHandlers.discarding());
    }

    private static void assertRestAllows(HttpClient client, RestAPIApplication rest, String method,
            String origin) throws Exception {
        var result = restRequest(client, rest, method, origin);
        assertEquals(List.of(origin), result.headers().allValues(ALLOW_ORIGIN), method + " for " + origin);
        assertTrue(result.statusCode() >= 200 && result.statusCode() < 300);
    }

    private static void assertRestDeniesPermission(HttpClient client, RestAPIApplication rest, String method,
            String origin) throws Exception {
        var result = restRequest(client, rest, method, origin);
        assertEquals(List.of(), result.headers().allValues(ALLOW_ORIGIN), method + " for " + origin);
        assertEquals(List.of(), result.headers().allValues(ALLOW_CREDENTIALS));
    }

    private static void assertGatewayResponse(Socket socket, String method, String origin, String expectedBody)
            throws Exception {
        String preflight = "OPTIONS".equals(method) ? "Access-Control-Request-Method: GET\r\n" : "";
        ProxyTestSupport.send(socket, method + " /api/shop/cors HTTP/1.1\r\nHost: localhost\r\nOrigin: "
                + origin + "\r\n" + preflight + "\r\n");
        String headers = ProxyTestSupport.headers(socket);
        assertTrue(headers.startsWith("HTTP/1.1 2"), headers);
        assertEquals(List.of(origin), headerValues(headers, ALLOW_ORIGIN));
        var contentLength = headerValues(headers, "Content-Length");
        if (!expectedBody.isEmpty()) assertEquals(List.of(Integer.toString(expectedBody.length())), contentLength);
        int length = contentLength.isEmpty() ? 0 : Integer.parseInt(contentLength.getFirst());
        assertEquals(expectedBody, new String(socket.getInputStream().readNBytes(length), StandardCharsets.US_ASCII));
    }

    private static List<String> headerValues(String headers, String name) {
        String prefix = name + ":";
        return headers.lines().filter(line -> line.regionMatches(true, 0, prefix, 0, prefix.length()))
                .map(line -> line.substring(prefix.length()).strip()).toList();
    }
}
