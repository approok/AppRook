package com.approok.web.app;

import java.util.*;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.*;
import com.approok.web.http.HttpEndpoint;
import com.approok.web.http.route.*;

/** Connection-scoped subscriptions. No periodic cluster scan or catalog polling. */
final class GatewayRouteDiscovery implements AutoCloseable {
    private final GatewayApplication application;
    private final GatewayRouteTable table;
    private final HttpRouteDelivery delivery;
    private final String session = UUID.randomUUID().toString();
    private final Map<String, ClusterNode> peers = new HashMap<>();
    private final Map<String, DrainAck> pendingDrains = new HashMap<>();
    private final Map<String, java.util.concurrent.CompletableFuture<Void>> drainWaiters = new HashMap<>();
    /** Keeps a withdrawn catalog and the acknowledgement request until matching exchanges drain. */
    private static final class DrainAck {
        final HttpRouteCatalog catalog;
        AbstractInteractMessage request;
        DrainAck(HttpRouteCatalog catalog, AbstractInteractMessage request) { this.catalog = catalog; this.request = request; }
    }
    private final List<AutoCloseable> registrations = new ArrayList<>();
    private boolean closed;
    GatewayRouteDiscovery(GatewayApplication application, GatewayRouteTable table) {
        this.application = application; this.table = table; delivery = new HttpRouteDelivery(application);
    }
    synchronized void start() {
        table.clear();
        registrations.add(application.cluster().getCommunicationSpi().registerSystemHandler(TcpMessageCode.TCP_HTTP_ROUTES_UPDATE, this::updated));
        registrations.add(application.cluster().addTopologyListener((type, node) -> {
            changed(type, node); return com.approok.core.async.Future.succeededFuture();
        }));
        table.reconcile();
        application.cluster().getNodes().values().forEach(node -> changed(TopologyChangeEventType.NODE_JOINED, node));
    }
    private synchronized void changed(TopologyChangeEventType type, ClusterNode node) {
        if (closed || node == null || node.id().equals(application.id())) return;
        if (type == TopologyChangeEventType.NODE_LEFT) {
            if (application.cluster().getNodes().get(node.id()) == node || peers.get(node.id()) != node) return;
            peers.remove(node.id()); delivery.remove(node.id());
            HttpEndpoint old = table.endpoint(node.id()); table.memberChanged(node.id()); prune(old);
            return;
        }
        if (node.nodeType() == NodeType.GatewayApp || !Boolean.TRUE.equals(node.attribute("hasHttpEndPoint"))
                || application.cluster().getNodes().get(node.id()) != node) return;
        table.memberChanged(node.id()); peers.put(node.id(), node);
        var connection = node.getComSocket();
        if (connection == null || !connection.isActive()) return;
        delivery.submit(node, TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE, new JsonObject().put("session", session), response -> {
            synchronized (this) {
                if (closed || peers.get(node.id()) != node || node.getComSocket() != connection) return true;
                JsonObject payload = response.getPayload().toJsonObject();
                if (Boolean.TRUE.equals(payload.getBoolean("unavailable")) || !session.equals(payload.getString("session"))) return false;
                return apply(node, connection, HttpRouteAdvertisement.fromJson(payload));
            }
        });
    }
    private synchronized void updated(AbstractInteractMessage request) {
        ClusterNode node = application.cluster().getNodes().get(request.getNodeId());
        try {
            JsonObject payload = request.getPayload().toJsonObject();
            if (closed || node == null || peers.get(node.id()) != node || !session.equals(payload.getString("session"))) {
                reply(request, new JsonObject().put("unavailable", true)); return;
            }
            if (!apply(node, request.getSocket(), HttpRouteAdvertisement.fromJson(payload))) {
                reply(request, new JsonObject().put("unavailable", true)); return;
            }
            HttpRouteCatalog current = table.catalog(node);
            if (!current.ready()) {
                DrainAck pending = pendingDrains.get(node.id());
                if (pending != null && pending.catalog.equals(current)) { pending.request = request; return; }
                DrainAck drain = new DrainAck(current, request);
                pendingDrains.put(node.id(), drain);
                awaitDrain(node.id());
            } else {
                pendingDrains.remove(node.id());
                reply(request, acknowledgement(current));
            }
        } catch (RuntimeException invalidCatalog) {
            request.setNodeId(application.id()).setCode(TcpMessageCode.TCP_HTTP_ROUTES_ACK).replyFail("Invalid HTTP route catalog");
        }
    }
    private JsonObject acknowledgement(HttpRouteCatalog catalog) {
        return new JsonObject().put("session", session).put("instance", catalog.instance()).put("revision", catalog.revision());
    }
    private void awaitDrain(String id) {
        if (drainWaiters.containsKey(id)) return;
        var waiter = table.whenDrained(id);
        drainWaiters.put(id, waiter);
        waiter.thenRun(() -> acknowledgeDrain(id, waiter));
    }
    private synchronized void acknowledgeDrain(String id, java.util.concurrent.CompletableFuture<Void> waiter) {
        if (closed || !drainWaiters.remove(id, waiter)) return;
        DrainAck drain = pendingDrains.get(id);
        if (drain == null) return;
        // A rollback may have resumed traffic before this callback acquired the discovery lock.
        if (!table.whenDrained(id).isDone()) { awaitDrain(id); return; }
        pendingDrains.remove(id);
        ClusterNode node = peers.get(id);
        if (node != null && drain.catalog.equals(table.catalog(node)))
            reply(drain.request, acknowledgement(drain.catalog).put("drained", true));
    }
    private boolean apply(ClusterNode node, Object connection, HttpRouteAdvertisement advertisement) {
        HttpRouteCatalog catalog = advertisement.catalog();
        if (!node.id().equals(catalog.nodeId()) || node.getComSocket() != connection) return false;
        HttpEndpoint old = table.endpoint(node.id());
        boolean applied = table.updateAdvertisement(node, connection, advertisement);
        if (applied) prune(old);
        HttpRouteCatalog current = table.catalog(node);
        return applied || current != null && current.instance().equals(catalog.instance()) && current.revision() >= catalog.revision();
    }
    private void prune(HttpEndpoint endpoint) {
        var server = application.webServer();
        var client = server == null ? null : server.getProxyClient();
        if (endpoint != null && client != null && !table.containsEndpoint(endpoint)) {
            client.health().forget(endpoint);
            client.retireEndpoint(endpoint);
        }
    }
    private void reply(AbstractInteractMessage request, JsonObject payload) {
        request.setNodeId(application.id()).setCode(TcpMessageCode.TCP_HTTP_ROUTES_ACK).replySuccess(payload);
    }
    @Override public synchronized void close() {
        if (closed) return; closed = true; delivery.close();
        table.clear(); // Fence late asynchronous selections before waiting for reservations.
        pendingDrains.clear();
        drainWaiters.clear();
        for (AutoCloseable registration : registrations) try { registration.close(); } catch (Exception ignored) {}
        for (ClusterNode node : peers.values()) {
            table.whenDrained(node.id()).thenRun(() -> {
                if (node.getComSocket() == null || !node.getComSocket().isActive()) return;
                try {
                    application.cluster().getCommunicationSpi().send(node, new TCPMessage().setCode(TcpMessageCode.TCP_HTTP_ROUTES_UNSUBSCRIBE)
                            .setPayload(new JsonObject().put("session", session).put("drained", true).toBuffer()), null);
                } catch (RuntimeException ignored) { /* Missing drain proof must fail a REST withdrawal closed. */ }
            });
        }
        peers.clear();
    }
}
