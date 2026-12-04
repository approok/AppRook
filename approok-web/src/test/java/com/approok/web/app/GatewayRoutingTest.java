package com.approok.web.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.approok.core.async.*;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.web.GatewaySpi;
import com.approok.web.http.*;
import com.approok.web.http.route.*;
import io.netty.channel.Channel;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.RoutingTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayRoutingTest {
    private static AsyncResult<HttpEndpoint> select(GatewayApplication gateway, String method, String path,
            Set<HttpEndpoint> excluded) throws Exception {
        CompletableFuture<AsyncResult<HttpEndpoint>> result = new CompletableFuture<>();
        gateway.mProxyHandler.handler(request(method, path), null, excluded, result::complete);
        return result.get(2, TimeUnit.SECONDS);
    }
    private static void status(int status, AsyncResult<?> result) {
        assertTrue(result.failed()); assertInstanceOf(HttpProxyRoutingException.class, result.cause());
        assertEquals(status, ((HttpProxyRoutingException) result.cause()).status().code());
    }
    private static class Spi implements GatewaySpi {
        public void forwarded(String id, HttpRequest request, Channel channel, JsonObject info) {}
        public void caughtException(String id, HttpRequest request, Channel channel, List<Map.Entry<String, ClusterNode>> nodes,
                ClusterNode selected, Throwable error) {}
        public void candidateNodesFound(String id, HttpRequest request, Channel channel, List<Map.Entry<String, ClusterNode>> nodes,
                Handler<AsyncResult<ClusterNode>> handler) { handler.handle(com.approok.core.async.Future.succeededFuture(null)); }
    }

    @Test void sameRootDifferentRoutesNeverCrossAndSharedRouteBalances() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            GatewayApplication gateway = fixture.gateway();
            fixture.advertise(gateway, "a", 9001, route("GET", "/shop/orders"), route("GET", "/shop/common"));
            fixture.advertise(gateway, "b", 9002, route("GET", "/shop/payments"), route("GET", "/shop/common"));
            Map<Integer, Integer> counts = new HashMap<>();
            for (int i = 0; i < 1000; i++) {
                assertEquals(9001, select(gateway, "GET", "/shop/orders?limit=5", Set.of()).result().getPort());
                assertEquals(9002, select(gateway, "GET", "/shop/payments/", Set.of()).result().getPort());
                int port = select(gateway, "GET", "/shop/common", Set.of()).result().getPort();
                counts.merge(port, 1, Integer::sum);
            }
            assertEquals(Set.of(9001, 9002), counts.keySet());
            assertTrue(counts.get(9001) > 300 && counts.get(9001) < 700, counts.toString());
        }
    }

    @Test void methodAndFullNestedPathDetermineCandidatesAndErrors() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            GatewayApplication gateway = fixture.gateway();
            fixture.advertise(gateway, "get", 9001, route("GET", "/shop/orders"));
            fixture.advertise(gateway, "post", 9002, route("POST", "/shop/orders"), route("GET", "/v2/shop/orders"));
            assertEquals(9001, select(gateway, "GET", "/shop/orders", Set.of()).result().getPort());
            assertEquals(9002, select(gateway, "POST", "/shop/orders", Set.of()).result().getPort());
            assertEquals(9002, select(gateway, "GET", "/v2/shop/orders", Set.of()).result().getPort());
            AsyncResult<HttpEndpoint> denied = select(gateway, "DELETE", "/shop/orders", Set.of());
            status(405, denied);
            assertEquals(Set.of("GET", "POST"), ((HttpProxyRoutingException) denied.cause()).allowedMethods());
            status(404, select(gateway, "GET", "/shop/unknown", Set.of()));
            status(404, select(gateway, "GET", "/shop/orders/child", Set.of()));
        }
    }

    @Test void exclusionsInactiveAndUnreadyNodesNeverWidenTheRoute() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            GatewayApplication gateway = fixture.gateway();
            ClusterNode a = fixture.advertise(gateway, "a", 9001, route("GET", "/shop/orders"));
            fixture.advertise(gateway, "wrong", 9002, route("GET", "/shop/payments"));
            HttpEndpoint aEndpoint = fixture.catalog(a, 1, true).endpoint();
            status(503, select(gateway, "GET", "/shop/orders", Set.of(aEndpoint)));
            ClusterNode c = fixture.advertise(gateway, "c", 9003, route("GET", "/shop/orders"));
            assertEquals(9003, select(gateway, "GET", "/shop/orders", Set.of(aEndpoint)).result().getPort());
            ((ActiveSocket) c.getComSocket()).active = false;
            status(503, select(gateway, "GET", "/shop/orders", Set.of(aEndpoint)));
            gateway.getRouteTable().update(a, a.getComSocket(), fixture.catalog(a, 2, false, route("GET", "/shop/orders")));
            status(503, select(gateway, "GET", "/shop/orders", Set.of()));
        }
    }

    @Test void spiCannotSelectOutsideCandidatesOrAStaleNodeAndAlwaysCompletesFailures() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            GatewayApplication gateway = fixture.gateway();
            ClusterNode a = fixture.advertise(gateway, "a", 9001, route("GET", "/shop/orders"));
            ClusterNode wrong = fixture.advertise(gateway, "wrong", 9002, route("GET", "/shop/payments"));
            gateway.setGatewaySpi(new Spi() {
                public void candidateNodesFound(String id, HttpRequest request, Channel channel,
                        List<Map.Entry<String, ClusterNode>> nodes, Handler<AsyncResult<ClusterNode>> handler) {
                    assertEquals(List.of(a), nodes.stream().map(Map.Entry::getValue).toList());
                    handler.handle(com.approok.core.async.Future.succeededFuture(wrong));
                }
            });
            status(503, select(gateway, "GET", "/shop/orders", Set.of()));
            AtomicReference<Handler<AsyncResult<ClusterNode>>> pending = new AtomicReference<>();
            gateway.setGatewaySpi(new Spi() {
                public void candidateNodesFound(String id, HttpRequest request, Channel channel,
                        List<Map.Entry<String, ClusterNode>> nodes, Handler<AsyncResult<ClusterNode>> handler) { pending.set(handler); }
            });
            AtomicInteger completions = new AtomicInteger(); AtomicReference<AsyncResult<HttpEndpoint>> result = new AtomicReference<>();
            gateway.mProxyHandler.handler(request("GET", "/shop/orders"), null, h -> { result.set(h); completions.incrementAndGet(); });
            gateway.getRouteTable().update(a, a.getComSocket(), fixture.catalog(a, 2, true, route("GET", "/shop/renamed")));
            pending.get().handle(com.approok.core.async.Future.succeededFuture(a));
            assertTrue(result.get().failed());
            pending.get().handle(com.approok.core.async.Future.succeededFuture(a)); assertEquals(1, completions.get());
            gateway.setGatewaySpi(new Spi() {
                public void candidateNodesFound(String id, HttpRequest request, Channel channel,
                        List<Map.Entry<String, ClusterNode>> nodes, Handler<AsyncResult<ClusterNode>> handler) {
                    handler.handle(com.approok.core.async.Future.failedFuture("SPI failed"));
                }
            });
            assertEquals("SPI failed", select(gateway, "GET", "/shop/renamed", Set.of()).cause().getMessage());
        }
    }

    @Test void exactSpecificityWinsAndFallbacksRemainSegmentBounded() throws Exception {
        try (RoutingTestSupport fixture = new RoutingTestSupport()) {
            GatewayApplication gateway = fixture.gateway();
            fixture.advertise(gateway, "parent", 9001, new HttpRouteDescriptor("GET", "/shop/orders", true));
            fixture.advertise(gateway, "exact", 9002, route("GET", "/shop/orders/latest"));
            fixture.advertise(gateway, "static", 9003, new HttpRouteDescriptor("GET", "/shop/assets", true));
            assertEquals(9002, select(gateway, "GET", "/shop/orders/latest", Set.of()).result().getPort());
            assertEquals(9001, select(gateway, "GET", "/shop/orders/123", Set.of()).result().getPort());
            assertEquals(9003, select(gateway, "GET", "/shop/assets/logo.svg", Set.of()).result().getPort());
            status(404, select(gateway, "GET", "/shop/ordersx/123", Set.of()));
            status(405, select(gateway, "POST", "/shop/assets/logo.svg", Set.of()));
        }
    }
}
