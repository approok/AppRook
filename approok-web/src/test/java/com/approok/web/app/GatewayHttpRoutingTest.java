package com.approok.web.app;

import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.async.Future;
import com.approok.core.socket.http.HttpServerDiagnostics.Kind;
import com.approok.core.traffic.TrafficDiagnostics.CountryGroup;
import com.approok.core.traffic.TrafficDiagnostics.Link;
import com.approok.core.traffic.TrafficDiagnostics.Protocol;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.*;
import com.approok.web.http.route.*;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.http.DefaultHttpContent;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.DefaultLastHttpContent;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.RoutingTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.approok.web.http.ProxyTestSupport.await;

class GatewayHttpRoutingTest {
    @Test void gatewayMetricsWaitForTheEndOfAStreamAndCountTruncationOnce() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport();
                ProxyTestSupport upstream = new ProxyTestSupport(new HttpClientConfig())) {
            GatewayApplication gateway = fixture.gateway();
            listen(gateway);
            gateway.webServer().requestHandler((request, channel, handler) ->
                    handler.handle(Future.succeededFuture(upstream.endpoint.forNode("upstream-fixture"))));
            var initial = gateway.httpServerDiagnostics().sample(gateway.id(), null).listeners().getFirst();
            assertEquals(Kind.GATEWAY, initial.kind());
            assertEquals("listening", initial.state());
            assertEquals(0, initial.configuredAddress().port());
            int port = initial.boundAddress().port();

            try (Socket client = new Socket("127.0.0.1", port)) {
                client.setSoTimeout(4000);
                ProxyTestSupport.send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n"
                        + "X-Forwarded-For: 8.8.8.8\r\nConnection: close\r\n\r\n");
                var backend = upstream.request();
                var header = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
                HttpUtil.setContentLength(header, 10);
                backend.writeAndFlush(header).sync();
                backend.writeAndFlush(new DefaultHttpContent(Unpooled.copiedBuffer("hello", StandardCharsets.US_ASCII))).sync();
                assertTrue(ProxyTestSupport.headers(client).startsWith("HTTP/1.1 200"));
                assertEquals("hello", new String(client.getInputStream().readNBytes(5), StandardCharsets.US_ASCII));
                var during = gateway.httpServerDiagnostics().sample(gateway.id(), null).listeners().getFirst();
                assertEquals(1, during.requests());
                assertEquals(0, during.completedRequests());
                assertTrue(during.statusCodes().isEmpty());
                backend.writeAndFlush(new DefaultLastHttpContent(Unpooled.copiedBuffer("world", StandardCharsets.US_ASCII))).sync();
                assertEquals("world", new String(client.getInputStream().readNBytes(5), StandardCharsets.US_ASCII));
                await(() -> gateway.httpServerDiagnostics().sample(gateway.id(), null).listeners().getFirst().completedRequests() == 1);
            }
            try (Socket client = new Socket("127.0.0.1", port)) {
                client.setSoTimeout(4000);
                ProxyTestSupport.send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n\r\n");
                var backend = upstream.request();
                var header = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
                HttpUtil.setContentLength(header, 10);
                backend.writeAndFlush(header).sync();
                backend.writeAndFlush(new DefaultHttpContent(Unpooled.copiedBuffer("hello", StandardCharsets.US_ASCII))).sync();
                assertTrue(ProxyTestSupport.headers(client).startsWith("HTTP/1.1 200"));
                backend.close().sync();
                assertEquals("hello", new String(client.getInputStream().readAllBytes(), StandardCharsets.US_ASCII));
                await(() -> gateway.httpServerDiagnostics().sample(gateway.id(), null).listeners().getFirst().abortedRequests() == 1);
            }
            var metrics = gateway.httpServerDiagnostics().sample(gateway.id(), null).listeners().getFirst();
            assertEquals(2, metrics.requests());
            assertEquals(1, metrics.completedRequests());
            assertEquals(Map.of(200, 1L), metrics.statusCodes());
            assertTrue(metrics.maxResponseNanos() > 0);
            var traffic = gateway.trafficDiagnostics().sample(gateway.id());
            assertEquals(List.of(new CountryGroup("PRIVATE", 1, 2)), traffic.gatewayIngress().groups());
            assertEquals(List.of(new Link(gateway.id(), "upstream-fixture", Protocol.HTTP, 2)), traffic.links());
        }
    }

    private record Response(String headers, String body) {}
    private static Response send(ProxyTestSupport proxy, String method, String path) throws Exception {
        try (Socket socket = proxy.client()) {
            ProxyTestSupport.send(socket, method + " " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nContent-Length: 0\r\n\r\n");
            String headers = ProxyTestSupport.headers(socket);
            String body = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new Response(headers, body);
        }
    }
    private static void handler(RestAPIApplication rest, HttpMethod method, String path, String name, AtomicInteger calls) {
        rest.getRouter().route(method, path).handler(ctx -> {
            calls.incrementAndGet();
            com.approok.web.HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, name + ":" + ctx.request().uri());
        });
    }
    private static ClusterNode advertiseRest(RoutingTestSupport fixture, GatewayApplication gateway, RestAPIApplication rest) {
        ClusterNode node = fixture.node(rest.id(), rest.getEndPointConfig().getRootPath(), rest.getEndPointConfig().getPort());
        gateway.cluster().getNodes().put(node.id(), node);
        assertTrue(gateway.getRouteTable().update(node, node.getComSocket(), rest.getRouteCatalog()));
        return node;
    }

    @Test void realHttpRoutesDisjointMethodsAndBalancesOnlyTheSharedEndpoint() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport(); ProxyTestSupport proxy = new ProxyTestSupport(new HttpClientConfig())) {
            RestAPIApplication a = fixture.listeningRest("/shop"), b = fixture.listeningRest("/shop");
            AtomicInteger aCalls = new AtomicInteger(), bCalls = new AtomicInteger();
            handler(a, HttpMethod.GET, "/orders", "a", aCalls);
            handler(b, HttpMethod.POST, "/orders", "b", bCalls);
            handler(b, HttpMethod.GET, "/payments", "b", bCalls);
            handler(a, HttpMethod.GET, "/common", "a", aCalls);
            handler(b, HttpMethod.GET, "/common", "b", bCalls);
            GatewayApplication gateway = fixture.gateway(); advertiseRest(fixture, gateway, a); advertiseRest(fixture, gateway, b);
            proxy.server.requestHandler(gateway.mProxyHandler);
            Response get = send(proxy, "GET", "/api/shop/orders/?q=%2F");
            assertTrue(get.headers.contains("200 OK"), get.toString()); assertEquals("a:/shop/orders/?q=%2F", get.body);
            assertEquals("b:/shop/orders", send(proxy, "POST", "/api/shop/orders").body);
            assertEquals("b:/shop/payments", send(proxy, "GET", "/api/shop/payments").body);
            Set<String> targets = new HashSet<>();
            for (int i = 0; i < 40; i++) targets.add(send(proxy, "GET", "/api/shop/common").body);
            assertEquals(Set.of("a:/shop/common", "b:/shop/common"), targets);
            int before = aCalls.get() + bCalls.get();
            Response wrongMethod = send(proxy, "DELETE", "/api/shop/orders");
            assertTrue(wrongMethod.headers.contains("405 Method Not Allowed"), wrongMethod.toString());
            assertTrue(wrongMethod.headers.toLowerCase(Locale.ROOT).contains("allow: get, post"));
            assertTrue(send(proxy, "GET", "/api/shop/missing").headers.contains("404 Not Found"));
            assertTrue(send(proxy, "GET", "/apix/shop/orders").headers.contains("400 Bad Request"));
            assertEquals(before, aCalls.get() + bCalls.get(), "errors must not hit any backend");
        }
    }

    @Test void connectionRefusalReroutesOnlyToAnotherNodeServingTheSameMethodAndPath() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport(); ProxyTestSupport proxy = new ProxyTestSupport(new HttpClientConfig())) {
            RestAPIApplication good = fixture.listeningRest("/shop"), unrelated = fixture.listeningRest("/shop");
            AtomicInteger goodCalls = new AtomicInteger(), wrongCalls = new AtomicInteger();
            handler(good, HttpMethod.GET, "/orders", "good", goodCalls);
            handler(unrelated, HttpMethod.GET, "/payments", "wrong", wrongCalls);
            GatewayApplication gateway = fixture.gateway();
            advertiseRest(fixture, gateway, good); advertiseRest(fixture, gateway, unrelated);
            int refusedPort;
            try (ServerSocket reserve = new ServerSocket(0, 0, InetAddress.getLoopbackAddress())) { refusedPort = reserve.getLocalPort(); }
            ClusterNode dead = fixture.advertise(gateway, "refused", refusedPort, route("GET", "/shop/orders"));
            AtomicInteger selections = new AtomicInteger();
            gateway.setGatewaySpi(new com.approok.web.GatewaySpi() {
                public void forwarded(String id, HttpRequest r, io.netty.channel.Channel c, com.approok.core.json.JsonObject info) {}
                public void caughtException(String id, HttpRequest r, io.netty.channel.Channel c,
                        List<Map.Entry<String, ClusterNode>> nodes, ClusterNode selected, Throwable error) {}
                public void candidateNodesFound(String id, HttpRequest r, io.netty.channel.Channel c,
                        List<Map.Entry<String, ClusterNode>> nodes, com.approok.core.async.Handler<com.approok.core.async.AsyncResult<ClusterNode>> h) {
                    assertTrue(nodes.stream().noneMatch(n -> n.getKey().equals(unrelated.id())));
                    selections.incrementAndGet();
                    h.handle(com.approok.core.async.Future.succeededFuture(nodes.stream().anyMatch(n -> n.getValue() == dead) ? dead : nodes.getFirst().getValue()));
                }
            });
            proxy.server.requestHandler(gateway.mProxyHandler);
            Response response = send(proxy, "GET", "/api/shop/orders");
            assertTrue(response.headers.contains("200 OK"), response.toString());
            assertEquals("good:/shop/orders", response.body);
            assertEquals(2, selections.get()); assertEquals(1, goodCalls.get()); assertEquals(0, wrongCalls.get());
            gateway.cluster().getNodes().remove(good.id()); gateway.getRouteTable().reconcile();
            response = send(proxy, "GET", "/api/shop/orders");
            assertTrue(response.headers.contains("503 Service Unavailable"), response.toString());
            assertEquals(0, wrongCalls.get());
        }
    }
}
