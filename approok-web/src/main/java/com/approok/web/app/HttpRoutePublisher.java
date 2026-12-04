package com.approok.web.app;

import java.util.*;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.type.NodeType;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import com.approok.web.http.route.HttpRouteCatalog;
import com.approok.web.http.route.HttpRouteAdvertisement;

/** REST owns catalogs. Subscribers receive acknowledged, coalesced updates over cluster sockets. */
final class HttpRoutePublisher {
    /**
     * Association between a subscribing node, its transport connection, and the current subscription session.
     */
    private record Subscriber(ClusterNode node, Object connection, String session) {}
    private final RestAPIApplication application;
    private final Map<String, Subscriber> subscribers = new HashMap<>();
    private final HttpRouteDelivery delivery;
    private final List<AutoCloseable> registrations = new ArrayList<>();
    private boolean closed;
    private Withdrawal withdrawal;
    /** Tracks the withdrawing catalog and the subscribers whose acknowledgement is still pending. */
    private static final class Withdrawal {
        final HttpRouteAdvertisement advertisement;
        final Set<String> pending;
        final Runnable drained;
        Withdrawal(HttpRouteAdvertisement advertisement, Set<String> pending, Runnable drained) {
            this.advertisement = advertisement; this.pending = pending; this.drained = drained;
        }
    }
    HttpRoutePublisher(RestAPIApplication application) {
        this.application = application; delivery = new HttpRouteDelivery(application);
        var spi = application.cluster().getCommunicationSpi();
        registrations.add(spi.registerSystemHandler(TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE, this::subscribe));
        registrations.add(spi.registerSystemHandler(TcpMessageCode.TCP_HTTP_ROUTES_UNSUBSCRIBE, this::unsubscribe));
        registrations.add(application.cluster().addTopologyListener((type, node) -> {
            synchronized (this) {
                Subscriber old = subscribers.get(node.id());
                if (old != null && (application.cluster().getNodes().get(node.id()) != old.node
                        || old.connection != old.node.getComSocket())) {
                    // Losing the mesh socket does not prove that HTTP requests have finished.
                    delivery.remove(node.id());
                }
            }
            return com.approok.core.async.Future.succeededFuture();
        }));
    }
    private synchronized void subscribe(AbstractInteractMessage request) {
        ClusterNode node = application.cluster().getNodes().get(request.getNodeId());
        if (closed || node == null || node.nodeType() != NodeType.GatewayApp) { reply(request, new JsonObject().put("unavailable", true)); return; }
        String session = request.getPayload().toJsonObject().getString("session");
        if (session == null || session.length() > 128) { reply(request, new JsonObject().put("unavailable", true)); return; }
        Subscriber previous = subscribers.put(node.id(), new Subscriber(node, node.getComSocket(), session));
        if (previous != null && !previous.session.equals(session)) delivery.remove(node.id());
        HttpRouteAdvertisement advertisement = application.routeAdvertisement();
        if (advertisement == null) reply(request, new JsonObject().put("unavailable", true));
        else reply(request, advertisement.toJson().put("session", session));
        if (withdrawal != null) {
            withdrawal.pending.add(node.id());
            send(subscribers.get(node.id()), withdrawal.advertisement);
        }
    }
    private synchronized void unsubscribe(AbstractInteractMessage request) {
        Subscriber subscriber = subscribers.get(request.getNodeId());
        if (subscriber != null && subscriber.session.equals(request.getPayload().toJsonObject().getString("session"))
                && Boolean.TRUE.equals(request.getPayload().toJsonObject().getBoolean("drained"))) {
            subscribers.remove(request.getNodeId()); delivery.remove(request.getNodeId());
            drained(request.getNodeId());
        }
        reply(request, new JsonObject().put("ok", true));
    }
    synchronized void changed(HttpRouteAdvertisement advertisement) {
        if (closed) return;
        for (Subscriber subscriber : subscribers.values()) {
            send(subscriber, advertisement);
        }
    }
    private void send(Subscriber subscriber, HttpRouteAdvertisement advertisement) {
        if (application.cluster().getNodes().get(subscriber.node.id()) != subscriber.node
                || subscriber.connection != subscriber.node.getComSocket()) return;
        delivery.submit(subscriber.node, TcpMessageCode.TCP_HTTP_ROUTES_UPDATE,
                () -> advertisement.toJson().put("session", subscriber.session),
                response -> acknowledged(subscriber, advertisement.catalog(), response));
    }
    synchronized void withdraw(HttpRouteAdvertisement advertisement, Runnable drained) {
        if (closed || withdrawal != null) throw new IllegalStateException("HTTP withdrawal already active or publisher closed");
        withdrawal = new Withdrawal(advertisement, new HashSet<>(subscribers.keySet()), drained);
        changed(advertisement);
        signalDrained();
    }
    private void drained(String id) {
        if (withdrawal != null && withdrawal.pending.remove(id)) signalDrained();
    }
    private void signalDrained() {
        if (withdrawal != null && withdrawal.pending.isEmpty())
            application.getContextEventLoopGroup().next().execute(withdrawal.drained);
    }
    /** Serialize commit with new subscriptions: a late subscriber must see the committed catalog. */
    synchronized boolean commitWithdrawal(long revision, Runnable commit) {
        if (withdrawal == null || withdrawal.advertisement.catalog().revision() != revision || !withdrawal.pending.isEmpty()) return false;
        withdrawal = null;
        commit.run();
        return true;
    }
    synchronized void cancelWithdrawal(long revision) {
        if (withdrawal != null && withdrawal.advertisement.catalog().revision() == revision) withdrawal = null;
    }
    private synchronized boolean acknowledged(Subscriber subscriber, HttpRouteCatalog catalog, AbstractInteractMessage response) {
        if (closed || subscribers.get(subscriber.node.id()) != subscriber) return true;
        JsonObject ack = response.getPayload().toJsonObject();
        if (Boolean.TRUE.equals(ack.getBoolean("unavailable"))) {
            return true; // Keep the drain obligation until an explicit drained unsubscribe or new session.
        }
        boolean valid = subscriber.session.equals(ack.getString("session")) && catalog.instance().equals(ack.getString("instance"))
                && ack.getLong("revision", -1L) >= catalog.revision();
        if (valid && withdrawal != null && withdrawal.advertisement.catalog().equals(catalog)
                && ack.getLong("revision", -1L) == catalog.revision() && Boolean.TRUE.equals(ack.getBoolean("drained")))
            drained(subscriber.node.id());
        return valid && (catalog.ready() || Boolean.TRUE.equals(ack.getBoolean("drained")));
    }
    private void reply(AbstractInteractMessage request, JsonObject payload) {
        request.setNodeId(application.id()).setCode(TcpMessageCode.TCP_HTTP_ROUTES_ACK).replySuccess(payload);
    }
    synchronized void close() {
        if (closed) return; closed = true; delivery.close(); subscribers.clear();
        for (AutoCloseable registration : registrations) try { registration.close(); } catch (Exception ignored) {}
    }
}
