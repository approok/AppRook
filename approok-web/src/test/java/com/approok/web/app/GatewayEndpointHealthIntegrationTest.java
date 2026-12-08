package com.approok.web.app;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.web.GatewaySpi;
import com.approok.web.config.*;
import com.approok.web.http.*;
import com.approok.web.http.HttpRequest;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.approok.web.app.RoutingTestSupport.*;
import static com.approok.web.http.ProxyTestSupport.await;
import static com.approok.web.http.HttpEndpointHealth.Status.*;

class GatewayEndpointHealthIntegrationTest {
    private static GatewayApplication gateway(RoutingTestSupport f, int threshold, long recovery) throws Exception {
        var gateway = f.gateway(); gateway.getEndPointConfig().setPort(ClusterProcessTestSupport.freePort());
        var config = GatewayConfig.getDefault();
        config.setProxyClientConfig(new HttpClientConfig().setEndpointFailureThreshold(threshold)
                .setEndpointRecoveryDelay(recovery).setMaxConnectionsPerEndpoint(8).setMaxTotalConnections(16));
        gateway.setGatewayConfig(config); listen(gateway); return gateway;
    }
    private static java.net.http.HttpRequest request(GatewayApplication gateway, String method, String path) {
        return java.net.http.HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + gateway.getEndPointConfig().getPort() + "/api/shop" + path))
                .timeout(Duration.ofSeconds(4)).method(method, java.net.http.HttpRequest.BodyPublishers.noBody()).build();
    }
    private static class Selection implements GatewaySpi {
        final AtomicInteger sequence = new AtomicInteger();
        final List<Set<String>> candidates = new CopyOnWriteArrayList<>();
        public void candidateNodesFound(String id, HttpRequest request, Channel ctx,
                List<Map.Entry<String, ClusterNode>> nodes, Handler<AsyncResult<ClusterNode>> handler) {
            candidates.add(nodes.stream().map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
            var chosen = nodes.stream().filter(e -> e.getKey().equals("bad")).findFirst()
                    .orElseGet(() -> nodes.get(Math.floorMod(sequence.getAndIncrement(), nodes.size())));
            handler.handle(Future.succeededFuture(chosen.getValue()));
        }
        public void forwarded(String id, HttpRequest request, Channel ctx, JsonObject info) {}
        public void caughtException(String id, HttpRequest request, Channel ctx,
                List<Map.Entry<String, ClusterNode>> nodes, ClusterNode selected, Throwable error) {}
    }

    @Test void sharedFailuresExcludeOnlyMatchingEndpointBeforeSpiAndPreserveLoadBalancing() throws Exception {
        try (var f = new RoutingTestSupport(); var client = HttpClient.newHttpClient()) {
            var gateway = gateway(f, 2, 60_000);
            for (String name : List.of("a", "b")) {
                var rest = f.listeningRest("/shop");
                rest.getRouter().route(HttpMethod.GET, "/common").handler(ctx ->
                        com.approok.web.HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, name));
                f.advertise(gateway, name, rest.getEndPointConfig().getPort(), route("GET", "/shop/common"));
            }
            var bad = f.advertise(gateway, "bad", ClusterProcessTestSupport.freePort(),
                    route("GET", "/shop/common"), route("GET", "/shop/only-bad"));
            var wrong = f.advertise(gateway, "wrong-route", ClusterProcessTestSupport.freePort(), route("POST", "/shop/different"));
            Selection selection = new Selection(); gateway.setGatewaySpi(selection);
            var pool = gateway.webServer().getProxyClient(); var endpoint = f.catalog(bad, 1, true).endpoint();
            for (int i = 0; i < 2; i++) assertEquals(200, client.send(request(gateway, "GET", "/common"), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertTrue(bad.getComSocket().isActive(), "HTTP health is independent of the cluster socket");
            assertEquals(OPEN, pool.health().snapshot(endpoint).status());
            assertEquals(2, pool.endpointSnapshots().stream().filter(s -> s.endpointKey.endsWith(":" + endpoint.getPort())).findFirst().orElseThrow().connFail);
            selection.candidates.clear(); Set<String> reached = new HashSet<>();
            for (int i = 0; i < 20; i++) reached.add(client.send(request(gateway, "GET", "/common"), HttpResponse.BodyHandlers.ofString()).body());
            assertEquals(Set.of("a", "b"), reached);
            assertTrue(selection.candidates.stream().allMatch(nodes -> nodes.equals(Set.of("a", "b"))));
            assertEquals(503, client.send(request(gateway, "GET", "/only-bad"), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(405, client.send(request(gateway, "POST", "/common"), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(404, client.send(request(gateway, "GET", "/unknown"), HttpResponse.BodyHandlers.ofString()).statusCode());
            assertEquals(2, pool.endpointSnapshots().stream().filter(s -> s.endpointKey.endsWith(":" + endpoint.getPort())).findFirst().orElseThrow().connFail);
            assertEquals(CLOSED, pool.health().snapshot(f.catalog(wrong, 1, true).endpoint()).status());

        }
    }
    @Test void asynchronousSpiCannotSelectEndpointThatBecameUnhealthy() throws Exception {
        try (var f = new RoutingTestSupport()) {
            var gateway = gateway(f, 1, 60_000);
            var bad = f.advertise(gateway, "bad", ClusterProcessTestSupport.freePort(), route("GET", "/shop/common"));
            var callback = new java.util.concurrent.atomic.AtomicReference<Handler<AsyncResult<ClusterNode>>>();
            gateway.setGatewaySpi(new Selection() {
                @Override public void candidateNodesFound(String id, HttpRequest request, Channel ctx,
                        List<Map.Entry<String, ClusterNode>> nodes, Handler<AsyncResult<ClusterNode>> handler) {
                    callback.set(handler);
                }
            });
            CompletableFuture<HttpEndpoint> selected = new CompletableFuture<>();
            gateway.mProxyHandler.handler(RoutingTestSupport.request("GET", "/shop/common"), null, result -> {
                if (result.succeeded()) selected.complete(result.result()); else selected.completeExceptionally(result.cause());
            });
            var endpoint = f.catalog(bad, 1, true).endpoint();
            gateway.webServer().getProxyClient().health().tryAcquire(endpoint).failed();
            callback.get().handle(Future.succeededFuture(bad));
            var failure = assertThrows(ExecutionException.class, () -> selected.get(1, TimeUnit.SECONDS));
            assertEquals(503, assertInstanceOf(HttpProxyRoutingException.class, failure.getCause()).status().code());
            assertEquals(0, gateway.webServer().getProxyClient().totalConnections());
        }
    }

    @Test void recoveryAdmitsOneHttpProbeWhileOtherRequestsUseHealthyNode() throws Exception {
        try (var f = new RoutingTestSupport(); var backend = new ProxyTestSupport(new HttpClientConfig()); var client = HttpClient.newHttpClient()) {
            var gateway = gateway(f, 1, 150);
            var good = f.listeningRest("/shop");
            good.getRouter().route(HttpMethod.GET, "/common").handler(ctx ->
                    com.approok.web.HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "good"));
            f.advertise(gateway, "good", good.getEndPointConfig().getPort(), route("GET", "/shop/common"));
            f.advertise(gateway, "bad", backend.endpoint.getPort(), route("GET", "/shop/common"), route("POST", "/shop/common"));
            gateway.setGatewaySpi(new Selection()); var health = gateway.webServer().getProxyClient().health();
            var failed = client.sendAsync(request(gateway, "POST", "/common"), HttpResponse.BodyHandlers.ofString());
            backend.request().close().sync(); assertEquals(502, failed.get(4, TimeUnit.SECONDS).statusCode());
            assertEquals(OPEN, health.snapshot(backend.endpoint).status());
            await(() -> health.isAvailable(backend.endpoint));
            var probe = client.sendAsync(request(gateway, "GET", "/common"), HttpResponse.BodyHandlers.ofString());
            var pending = backend.request();
            assertEquals(HALF_OPEN, health.snapshot(backend.endpoint).status());
            List<CompletableFuture<HttpResponse<String>>> concurrent = new ArrayList<>();
            for (int i = 0; i < 16; i++) concurrent.add(client.sendAsync(request(gateway, "GET", "/common"), HttpResponse.BodyHandlers.ofString()));
            for (var response : concurrent) assertEquals("good", response.get(4, TimeUnit.SECONDS).body());
            assertTrue(backend.requests.isEmpty(), "only one probe may reach the recovering endpoint");
            respond(pending); assertEquals("recovered", probe.get(4, TimeUnit.SECONDS).body());
            assertEquals(CLOSED, health.snapshot(backend.endpoint).status());
            var restored = client.sendAsync(request(gateway, "GET", "/common"), HttpResponse.BodyHandlers.ofString());
            respond(backend.request()); assertEquals("recovered", restored.get(4, TimeUnit.SECONDS).body());
            assertEquals(0, health.snapshot(backend.endpoint).consecutiveFailures());
        }
    }
    @Test void twoChoicesPrefersTheFreeEndpointIncludingWhenOneAddressHasTwoNodeIds() throws Exception {
        var old = com.approok.core.json.Json.decodeValue("{}", GatewayConfig.class);
        assertEquals(GatewayConfig.LoadBalancingPolicy.RANDOM, old.getLoadBalancingPolicy());
        assertFalse(old.isRerouteOnEndpointQueueFull());
        var config = com.approok.core.json.Json.decodeValue(
                "{\"loadBalancingPolicy\":\"LEAST_LOADED_OF_TWO\",\"rerouteOnEndpointQueueFull\":true}", GatewayConfig.class);
        assertTrue(config.isRerouteOnEndpointQueueFull());
        try (var f = new RoutingTestSupport(); var busy = new ProxyTestSupport(new HttpClientConfig());
                var client = HttpClient.newHttpClient()) {
            var gateway = f.gateway();
            gateway.getEndPointConfig().setPort(ClusterProcessTestSupport.freePort());
            gateway.setGatewayConfig(config);
            listen(gateway);
            var pool = gateway.webServer().getProxyClient();
            var common = route("GET", "/shop/common");
            f.advertise(gateway, "busy", busy.endpoint.getPort(), common, route("GET", "/shop/hold"));
            f.advertise(gateway, "same-address", busy.endpoint.getPort(), common);
            var free = f.listeningRest("/shop");
            free.getRouter().route(HttpMethod.GET, "/common").handler(ctx ->
                    com.approok.web.HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "free"));
            f.advertise(gateway, "free", free.getEndPointConfig().getPort(), common);
            var held = client.sendAsync(request(gateway, "GET", "/hold"), HttpResponse.BodyHandlers.ofString());
            var pending = busy.request();
            assertEquals(1, pool.activeRequests(busy.endpoint));
            HttpEndpoint freeEndpoint = gateway.getRouteTable().endpoint("free");
            for (int i = 0; i < 8; i++) {
                assertEquals("free", client.send(request(gateway, "GET", "/common"), HttpResponse.BodyHandlers.ofString()).body());
                await(() -> pool.activeRequests(freeEndpoint) == 0);
            }
            respond(pending);
            assertEquals("recovered", held.get(4, TimeUnit.SECONDS).body());
            await(() -> pool.activeRequests(busy.endpoint) == 0);
            var snapshot = pool.endpointSnapshots().stream().filter(s -> s.endpointKey.equals(busy.endpoint.toString()))
                    .findFirst().orElseThrow();
            assertEquals(1, snapshot.finishedAssignments);
            assertTrue(snapshot.assignmentNanos > 0);
        }
    }

    @Test void unsentPostCanUseSpareEndpointExactlyOnce() throws Exception {
        checkFullQueue(true, 4, true);
    }

    @Test void fullGlobalQueueStopsSpillover() throws Exception {
        checkFullQueue(true, 1, false);
    }

    @Test void endpointQueueOverflowRetainsDefault503() throws Exception {
        checkFullQueue(false, 4, false);
    }

    private void checkFullQueue(boolean reroute, int globalWaiters, boolean expectSpillover) throws Exception {
        try (var f = new RoutingTestSupport(); var busy = new ProxyTestSupport(new HttpClientConfig());
                var spare = new ProxyTestSupport(new HttpClientConfig()); var client = HttpClient.newHttpClient()) {
            var gateway = f.gateway();
            gateway.getEndPointConfig().setPort(ClusterProcessTestSupport.freePort());
            var config = GatewayConfig.getDefault();
            config.setProxyClientConfig(new HttpClientConfig().setMaxConnectionsPerEndpoint(1)
                    .setMaxPendingAcquiresPerEndpoint(1).setMaxPendingAcquires(globalWaiters));
            config.setRerouteOnEndpointQueueFull(reroute);
            gateway.setGatewayConfig(config);
            var selection = new Selection(); // Prefer "bad" if offered, even when its queue is full.
            gateway.setGatewaySpi(selection);
            listen(gateway);
            var pool = gateway.webServer().getProxyClient();
            var common = route("POST", "/shop/common");
            f.advertise(gateway, "bad", busy.endpoint.getPort(), route("GET", "/shop/hold"), common);
            f.advertise(gateway, "spare", spare.endpoint.getPort(), common);
            var hold = request(gateway, "GET", "/hold");
            var first = client.sendAsync(hold, HttpResponse.BodyHandlers.ofString());
            var pending = busy.request();
            var second = client.sendAsync(hold, HttpResponse.BodyHandlers.ofString());
            await(() -> pool.endpointSnapshots().getFirst().waiters == 1);
            assertEquals(2, pool.activeRequests(busy.endpoint));
            selection.candidates.clear();
            var post = java.net.http.HttpRequest.newBuilder(request(gateway, "POST", "/common").uri())
                    .timeout(Duration.ofSeconds(4)).POST(java.net.http.HttpRequest.BodyPublishers.ofString("order-42")).build();
            var third = client.sendAsync(post, HttpResponse.BodyHandlers.ofString());
            if (expectSpillover) {
                respond(spare.request());
                assertEquals("order-42", spare.requestBodies.poll());
                assertEquals("recovered", third.get(4, TimeUnit.SECONDS).body());
                assertEquals(List.of(Set.of("bad", "spare"), Set.of("spare")), selection.candidates);
            } else {
                assertEquals(503, third.get(4, TimeUnit.SECONDS).statusCode());
                assertEquals(List.of(Set.of("bad", "spare")), selection.candidates);
            }
            respond(pending);
            respond(busy.request());
            assertEquals(200, first.get(4, TimeUnit.SECONDS).statusCode());
            assertEquals(200, second.get(4, TimeUnit.SECONDS).statusCode());
            await(() -> pool.activeRequests(busy.endpoint) == 0 && pool.activeRequests(spare.endpoint) == 0);
            var snapshot = pool.endpointSnapshots().stream().filter(s -> s.endpointKey.equals(busy.endpoint.toString()))
                    .findFirst().orElseThrow();
            assertEquals(1, snapshot.queueWaits);
            assertTrue(snapshot.queueWaitNanos > 0);
            assertEquals(3, snapshot.finishedAssignments);
            assertEquals(List.of("", ""), List.copyOf(busy.requestBodies));
            assertTrue(spare.requestBodies.isEmpty());
        }
    }

    private static void respond(ChannelHandlerContext backend) throws Exception {
        var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK,
                Unpooled.copiedBuffer("recovered", java.nio.charset.StandardCharsets.UTF_8));
        io.netty.handler.codec.http.HttpUtil.setContentLength(response, response.content().readableBytes());
        backend.writeAndFlush(response).sync();
    }
}
