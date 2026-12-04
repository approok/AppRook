package com.approok.web.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.*;
import com.approok.core.socket.spi.*;
import com.approok.core.type.*;
import com.approok.web.http.route.GatewayRouteTable;
import io.netty.channel.ChannelFuture;
import org.junit.jupiter.api.Test;
import static com.approok.web.app.RoutingTestSupport.*;
import static com.approok.web.http.ProxyTestSupport.await;
import static org.junit.jupiter.api.Assertions.*;

class HttpRouteScaleTest {
    static class Members extends ConcurrentHashMap<String, ClusterNode> {
        int scans;
        @Override public Collection<ClusterNode> values() { scans++; return super.values(); }
        @Override public Set<Map.Entry<String, ClusterNode>> entrySet() { scans++; return super.entrySet(); }
    }
    @Test void tenThousandCatalogUpdatesOnlyIndexTheAffectedNode() throws Exception {
        try (var f = new RoutingTestSupport()) {
            var socket = f.connection(); var nodes = new Members(); var table = new GatewayRouteTable(() -> nodes);
            for (int i = 0; i < 10_000; i++) {
                var node = new ClusterNode(); node.setId("node-" + i); node.setNodeType(NodeType.RestAPIApp);
                node.setAttributes(new HashMap<>(Map.of("hasHttpEndPoint", true, "endPointConfiguration",
                        new JsonObject().put("rootPath", "/shop").put("host", "127.0.0.1").put("port", 9000 + i).encode())));
                node.setComSocket(socket); nodes.put(node.id(), node);
                assertTrue(table.update(node, socket, f.catalog(node, 1, true, route("GET", "/shop/" + i))));
            }
            assertEquals(0, nodes.scans, "catalog arrival must not enumerate every cluster node");
            assertEquals("node-9999", table.candidates("GET", "/shop/9999", Set.of()).getFirst().node().id());
            var changed = nodes.get("node-5000");
            table.update(changed, socket, f.catalog(changed, 2, true, route("POST", "/shop/new")));
            assertEquals("node-5000", table.candidates("POST", "/shop/new", Set.of()).getFirst().node().id());
            nodes.remove(changed.id()); table.memberChanged(changed.id());
            assertFalse(table.containsEndpoint(f.catalog(changed, 2, true).endpoint()));
            assertEquals(0, nodes.scans); assertEquals(9999, table.endpoints().size());
        }
    }
    static class HoldingTransport extends CommunicationSpi {
        final AtomicInteger sends = new AtomicInteger();
        final Queue<Runnable> replies = new ConcurrentLinkedQueue<>();
        HoldingTransport(GatewayApplication app) { super(app, app.cluster(), new CommunicationSpiConfig()); }
        @Override public ChannelFuture send(ClusterNode node, AbstractInteractMessage message, int timeout, Handler<AbstractInteractMessage> handler) {
            addHandlerToRequestQueue(message.getId(), "catalog", timeout, handler); sends.incrementAndGet();
            replies.add(() -> handler.handle(new TCPMessage().setNodeId(node.id()).setSocket(node.getComSocket())
                    .setPayload(message.getPayload()).setStatus(AsyncMessageStatus.SUCCEEDED)));
            return null;
        }
        int pendingRequests() { return mRequestQueue.size(); }
    }
    @Test void payloadFailureIsRetriedAndDoesNotStrandThePeer() throws Exception {
        try (var f = new RoutingTestSupport()) {
            var gateway = f.gateway(); var transport = new HoldingTransport(gateway); gateway.cluster().setCommunicationSpi(transport);
            var node = f.node("peer", "/shop", 9000); gateway.cluster().getNodes().put(node.id(), node);
            var attempts = new AtomicInteger();
            try (var delivery = new HttpRouteDelivery(gateway, 1, 1000, 10)) {
                delivery.submit(node, TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE, () -> {
                    if (attempts.getAndIncrement() == 0) throw new IllegalStateException("serialization failed");
                    return new JsonObject().put("revision", 1);
                }, ack -> true);
                await(() -> !transport.replies.isEmpty()); transport.replies.remove().run();
                await(() -> transport.pendingRequests() == 0);
                assertEquals(2, attempts.get()); assertEquals(1, transport.sends.get());
            }
        }
    }
    @Test void tenThousandPeersHaveBoundedRequestsLazyPayloadsAndCancelCleanly() throws Exception {
        try (var f = new RoutingTestSupport()) {
            var gateway = f.gateway(); var transport = new HoldingTransport(gateway); gateway.cluster().setCommunicationSpi(transport);
            var socket = f.connection(); var encoded = new AtomicInteger();
            try (var delivery = new HttpRouteDelivery(gateway, 16, 30_000, 200)) {
                for (int i = 0; i < 10_000; i++) {
                    var node = new ClusterNode(); node.setId("peer-" + i); node.setComSocket(socket);
                    gateway.cluster().getNodes().put(node.id(), node);
                    delivery.submit(node, TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE,
                            () -> { encoded.incrementAndGet(); return new JsonObject().put("revision", 1); }, ack -> true);
                }
                await(() -> transport.sends.get() >= 16);
                var loop = gateway.getContextEventLoopGroup().next();
                loop.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(16, transport.sends.get());
                assertEquals(16, transport.pendingRequests()); assertEquals(16, encoded.get());
                transport.replies.remove().run(); await(() -> transport.sends.get() == 17);
                assertEquals(16, transport.pendingRequests());
                delivery.close(); loop.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(0, transport.pendingRequests());
                for (Runnable late : transport.replies) late.run();
                loop.submit(() -> {}).get(5, TimeUnit.SECONDS);
                assertEquals(17, transport.sends.get());
            }
        }
    }
}
