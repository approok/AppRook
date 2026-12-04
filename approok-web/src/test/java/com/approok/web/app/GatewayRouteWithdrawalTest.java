package com.approok.web.app;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.concurrent.*;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.*;
import com.approok.web.http.route.*;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.RoutingTestSupport.listen;
import static com.approok.web.http.ProxyTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

class GatewayRouteWithdrawalTest {
    private static void add(GatewayRouteDiscoveryTest.Network n, String name, String path) throws Exception {
        HttpRoute route = n.rest.getRouter().route(name, path, HttpMethod.GET);
        route.handler(ctx -> com.approok.web.HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "old"));
        result(route.whenApplied());
    }
    private static boolean local(GatewayRouteDiscoveryTest.Network n, String path) {
        return n.rest.getRouter().routeDescriptors().stream().anyMatch(r -> r.path().equals(path));
    }
    private static Runnable reserve(GatewayRouteDiscoveryTest.Network n, String path) {
        return n.gateway.getRouteTable().reserve(n.candidates(path).getFirst(), "GET", path);
    }
    private static void sendRequest(Socket socket, String path) throws Exception {
        send(socket, "GET /api" + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
    }
    private static void respond(HttpRoutingContext ctx) {
        com.approok.web.HttpUtil.endResponse(ctx.response(), HttpResponseStatus.OK, "old");
    }

    @Test void withdrawalWaitsForPoolWaitersAndActiveRequestsBeforeRemovingLocalRoute() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network();
             var proxy = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1));
             Socket first = proxy.client(); Socket queued = proxy.client(); Socket later = proxy.client()) {
            listen(n.rest);
            var requests = new LinkedBlockingQueue<HttpRoutingContext>();
            var route = n.rest.getRouter().route("slow", "/slow", HttpMethod.GET);
            route.handler(requests::add); result(route.whenApplied());
            n.discovery.start(); n.current(); proxy.server.requestHandler(n.gateway.mProxyHandler);
            sendRequest(first, "/shop/slow"); HttpRoutingContext one = requests.poll(3, TimeUnit.SECONDS); assertNotNull(one);
            sendRequest(queued, "/shop/slow");
            await(() -> proxy.pool.endpointSnapshots().stream().anyMatch(s -> s.waiters == 1));
            var removed = n.rest.getRouter().removeRouteAsync("slow");
            await(() -> n.status("/shop/slow") == 503);
            assertFalse(removed.isComplated()); assertTrue(local(n, "/shop/slow"));
            sendRequest(later, "/shop/slow"); assertTrue(headers(later).contains("503"));
            respond(one); assertTrue(headers(first).contains("200"));
            assertEquals("old", new String(first.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            HttpRoutingContext two = requests.poll(3, TimeUnit.SECONDS); assertNotNull(two, "reserved pool waiter must retain its route");
            assertFalse(removed.isComplated()); assertTrue(local(n, "/shop/slow"));
            respond(two); assertTrue(headers(queued).contains("200")); queued.getInputStream().readAllBytes();
            result(removed); n.current(); assertFalse(local(n, "/shop/slow")); assertEquals(404, n.status("/shop/slow"));
            assertTrue(n.gateway.getRouteTable().whenDrained(n.rest.id()).isDone());
            await(() -> proxy.pool.totalIdleSockets() == 1);
            assertTrue(requests.isEmpty());
        }
    }

    @Test void lostDrainAckRollsBackAndLateAckCannotCommitTimedOutRemoval() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            listen(n.rest); add(n, "old", "/old"); n.discovery.start(); n.current();
            n.rest.getEndPointConfig().setRouteDrainTimeout(250); n.publisherTransport.delay = true;
            var removed = n.rest.getRouter().removeRouteAsync("old");
            await(() -> !n.publisherTransport.delayed.isEmpty());
            assertTrue(local(n, "/shop/old")); assertEquals(503, n.status("/shop/old"));
            assertInstanceOf(TimeoutException.class, assertThrows(ExecutionException.class, () -> result(removed)).getCause());
            assertTrue(n.rest.getRouteCatalog().ready()); assertTrue(local(n, "/shop/old"));
            n.publisherTransport.delay = false;
            Runnable ack; while ((ack = n.publisherTransport.delayed.poll()) != null) ack.run();
            n.current(); assertTrue(n.available("/shop/old")); assertTrue(local(n, "/shop/old"));
            n.rest.getEndPointConfig().setRouteDrainTimeout(2000);
            result(n.rest.getRouter().removeRouteAsync("old")); n.current(); assertFalse(local(n, "/shop/old"));
        }
    }

    @Test void replacementAndHandlerRemovalRemainDeferredUntilDrain() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            listen(n.rest); add(n, "named", "/old"); n.discovery.start(); n.current();
            Runnable reservation = reserve(n, "/shop/old");
            var replacement = n.rest.getRouter().route("named", "/new", HttpMethod.POST);
            replacement.handler(ctx -> {});
            await(() -> n.status("/shop/old") == 503);
            assertTrue(local(n, "/shop/old")); assertFalse(local(n, "/shop/new"));
            reservation.run(); result(replacement.whenApplied()); n.current();
            assertFalse(local(n, "/shop/old")); assertTrue(local(n, "/shop/new"));
            var candidate = n.gateway.getRouteTable().candidates("POST", "/shop/new", Set.of()).getFirst();
            reservation = n.gateway.getRouteTable().reserve(candidate, "POST", "/shop/new");
            replacement.handler(null);
            await(() -> !n.rest.getRouteCatalog().ready()); assertNotNull(replacement.handler());
            reservation.run(); result(replacement.whenApplied()); n.current(); assertNull(replacement.handler());
            assertFalse(local(n, "/shop/new"));
        }
    }

    @Test void sessionResetCannotEraseReservationsOrSendEarlyUnsubscribeProof() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            listen(n.rest); add(n, "old", "/old"); n.discovery.start(); n.current();
            Runnable release = reserve(n, "/shop/old");
            n.discovery.close(); // Clears selection; unsubscribe must wait for the old request.
            var removed = n.rest.getRouter().removeRouteAsync("old");
            Thread.sleep(100); assertFalse(removed.isComplated()); assertTrue(local(n, "/shop/old"));
            assertFalse(n.gateway.getRouteTable().whenDrained(n.rest.id()).isDone());
            release.run(); release.run(); result(removed); assertFalse(local(n, "/shop/old"));
        }
    }

    @Test void plannedHttpStopWaitsForDrainAndTimeoutKeepsListenerAndRoutesAlive() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            listen(n.rest); add(n, "old", "/old"); n.discovery.start(); n.current();
            Runnable release = reserve(n, "/shop/old");
            n.rest.getEndPointConfig().setRouteDrainTimeout(200);
            var stopped = n.rest.webServer().stopGracefully();
            await(() -> n.status("/shop/old") == 503);
            assertFalse(stopped.isComplated()); assertTrue(local(n, "/shop/old"));
            assertThrows(ExecutionException.class, () -> result(stopped)); n.current();
            try (Socket socket = new Socket("127.0.0.1", n.rest.getEndPointConfig().getPort())) {
                socket.setSoTimeout(2000); send(socket, "GET /shop/old HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
                assertTrue(headers(socket).contains("200"));
            }
            n.rest.getEndPointConfig().setRouteDrainTimeout(2000);
            var retried = n.rest.webServer().stopGracefully();
            await(() -> n.status("/shop/old") == 503); assertFalse(retried.isComplated());
            release.run(); result(retried); assertFalse(n.rest.getRouteCatalog().ready());
            assertFalse(n.rest.webServer().isListening());
            // Windows can complete a raced TCP handshake before observing the listener's close.
            try (Socket socket = new Socket("127.0.0.1", n.rest.getEndPointConfig().getPort())) {
                socket.setSoTimeout(2000); send(socket, "GET /shop/old HTTP/1.1\r\nHost: localhost\r\n\r\n");
                assertEquals("", headers(socket));
            } catch (java.io.IOException closed) { /* Refusal/reset is also a closed listener. */ }
        }
    }

    @Test void disconnectedGatewayIsNotTreatedAsDrained() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            listen(n.rest); add(n, "old", "/old"); n.discovery.start(); n.current();
            Runnable release = reserve(n, "/shop/old");
            n.nodes.remove(n.gateway.id()); n.event(com.approok.core.type.TopologyChangeEventType.NODE_LEFT, n.gateway);
            n.rest.getEndPointConfig().setRouteDrainTimeout(150);
            var removed = n.rest.getRouter().removeRouteAsync("old");
            assertThrows(ExecutionException.class, () -> result(removed)); assertTrue(local(n, "/shop/old"));
            release.run(); n.nodes.put(n.gateway.id(), n.gateway);
            n.event(com.approok.core.type.TopologyChangeEventType.NODE_RECONNECTED, n.rest); n.current();
            n.rest.getEndPointConfig().setRouteDrainTimeout(2000);
            result(n.rest.getRouter().removeRouteAsync("old")); n.current(); assertFalse(local(n, "/shop/old"));
        }
    }

    @Test void cancelledPoolWaiterReleasesItsReservationWithoutForwarding() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network();
             var proxy = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1));
             Socket client = proxy.client()) {
            listen(n.rest);
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var route = n.rest.getRouter().route("old", "/old", HttpMethod.GET);
            route.handler(ctx -> { calls.incrementAndGet(); respond(ctx); }); result(route.whenApplied());
            n.discovery.start(); n.current(); proxy.server.requestHandler(n.gateway.mProxyHandler);
            var endpoint = n.rest.getRouteCatalog().endpoint();
            var occupied = result(proxy.pool.acquire(endpoint));
            sendRequest(client, "/shop/old");
            await(() -> proxy.pool.endpointSnapshots().stream().anyMatch(s -> s.waiters == 1));
            var removed = n.rest.getRouter().removeRouteAsync("old");
            await(() -> n.status("/shop/old") == 503); assertFalse(removed.isComplated());
            client.close(); result(removed); n.current();
            proxy.pool.release(endpoint, occupied);
            await(() -> proxy.pool.totalIdleSockets() == 1);
            assertEquals(0, calls.get()); assertTrue(n.gateway.getRouteTable().whenDrained(n.rest.id()).isDone());
        }
    }

    @Test void newExactPathWaitsForRequestsUsingTheExistingParentFallback() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            n.rest.getEndPointConfig().setOnNotFoundHandleParentPath(true);
            listen(n.rest); add(n, "parent", "/parent"); n.discovery.start(); n.current();
            Runnable release = reserve(n, "/shop/parent/child");
            var exact = n.rest.getRouter().route("child", "/parent/child", HttpMethod.POST); exact.handler(ctx -> {});
            await(() -> n.status("/shop/parent/child") == 503);
            assertFalse(local(n, "/shop/parent/child")); assertFalse(exact.whenApplied().isComplated());
            release.run(); result(exact.whenApplied()); n.current();
            assertEquals(405, n.status("/shop/parent/child"));
            assertEquals(1, n.gateway.getRouteTable().candidates("POST", "/shop/parent/child", Set.of()).size());
        }
    }

    @Test void asynchronousSelectionCannotReserveAnAlreadyWithdrawnRoute() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network();
             var proxy = new ProxyTestSupport(new HttpClientConfig()); Socket client = proxy.client()) {
            listen(n.rest); add(n, "old", "/old"); n.discovery.start(); n.current();
            var selected = new java.util.concurrent.atomic.AtomicReference<com.approok.core.async.Handler<
                    com.approok.core.async.AsyncResult<com.approok.core.cluster.ClusterNode>>>();
            n.gateway.setGatewaySpi(new com.approok.web.GatewaySpi() {
                public void candidateNodesFound(String id, HttpRequest request, io.netty.channel.Channel channel,
                        java.util.List<java.util.Map.Entry<String, com.approok.core.cluster.ClusterNode>> candidates,
                        com.approok.core.async.Handler<com.approok.core.async.AsyncResult<com.approok.core.cluster.ClusterNode>> callback) {
                    selected.set(callback);
                }
                public void forwarded(String id, HttpRequest request, io.netty.channel.Channel channel, com.approok.core.json.JsonObject info) {}
                public void caughtException(String id, HttpRequest request, io.netty.channel.Channel channel,
                        java.util.List<java.util.Map.Entry<String, com.approok.core.cluster.ClusterNode>> candidates,
                        com.approok.core.cluster.ClusterNode node, Throwable failure) {}
            });
            proxy.server.requestHandler(n.gateway.mProxyHandler); sendRequest(client, "/shop/old");
            await(() -> selected.get() != null);
            result(n.rest.getRouter().removeRouteAsync("old")); n.current();
            selected.get().handle(com.approok.core.async.Future.succeededFuture(n.rest));
            assertTrue(headers(client).contains("404"));
            assertEquals(0, proxy.pool.totalConnections()); assertTrue(n.gateway.getRouteTable().whenDrained(n.rest.id()).isDone());
        }
    }

    @Test void gatewayJoiningDuringWithdrawalMustAlsoDrainItsOlderHttpSession() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            listen(n.rest); add(n, "old", "/old"); n.discovery.start(); n.current();
            var second = n.fixture.prepare(new GatewayRouteDiscoveryTest.Gateway(), "/api");
            second.setComSocket(n.fixture.connection()); n.nodes.put(second.id(), second); n.peers.put(second.id(), second);
            var cluster = new com.approok.core.cluster.Cluster(); cluster.setNodes(n.nodes); cluster.setContext(second); second.cluster(cluster);
            cluster.setCommunicationSpi(new GatewayRouteDiscoveryTest.Transport(second, cluster, n.peers));
            assertTrue(second.getRouteTable().update(n.rest, n.rest.getComSocket(), n.rest.getRouteCatalog()));
            Runnable oldSession = second.getRouteTable().reserve(second.getRouteTable().candidates("GET", "/shop/old", Set.of()).getFirst(),
                    "GET", "/shop/old");
            Runnable firstSession = reserve(n, "/shop/old");
            var removed = n.rest.getRouter().removeRouteAsync("old"); await(() -> n.status("/shop/old") == 503);
            try (var newSession = new GatewayRouteDiscovery(second, second.getRouteTable())) {
                newSession.start();
                await(() -> second.getRouteTable().catalog(n.rest) != null);
                assertFalse(second.getRouteTable().catalog(n.rest).ready());
                firstSession.run(); Thread.sleep(75);
                assertFalse(removed.isComplated()); assertTrue(local(n, "/shop/old"));
                oldSession.run(); result(removed); n.current(); assertFalse(local(n, "/shop/old"));
            }
        }
    }

    @Test void repeatedTimeoutsKeepOnlyOneDrainWaiterAndMutationQueueIsBounded() throws Exception {
        try (var n = new GatewayRouteDiscoveryTest.Network()) {
            listen(n.rest); add(n, "old", "/old"); n.discovery.start(); n.current();
            Runnable release = reserve(n, "/shop/old");
            n.rest.getEndPointConfig().setRouteDrainTimeout(125);
            for (int i = 0; i < 3; i++) {
                var removed = n.rest.getRouter().removeRouteAsync("old");
                assertThrows(ExecutionException.class, () -> result(removed)); n.current();
                assertTrue(n.gateway.getRouteTable().whenDrained(n.rest.id()).getNumberOfDependents() <= 1);
                assertTrue(local(n, "/shop/old"));
            }
            n.rest.getEndPointConfig().setRouteDrainTimeout(4000);
            com.approok.core.async.Future<Void> last = null;
            for (int i = 0; i < 1024; i++) last = n.rest.getRouter().removeRouteAsync("missing-" + i);
            var rejected = n.rest.getRouter().removeRouteAsync("old");
            assertTrue(rejected.isComplated()); assertTrue(rejected.failed());
            assertTrue(rejected.cause().getMessage().contains("queue is full"));
            release.run(); result(last); n.current(); assertTrue(local(n, "/shop/old"));
        }
    }
}
