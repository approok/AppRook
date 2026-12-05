package com.approok.mqtt.broker;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CancellationException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoop;
import io.netty.channel.group.DefaultChannelGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.mqtt.MqttDecoder;
import io.netty.handler.codec.mqtt.MqttEncoder;
import io.netty.handler.codec.mqtt.MqttPublishMessage;
import io.netty.handler.codec.mqtt.MqttQoS;
import io.netty.handler.timeout.ReadTimeoutHandler;
import io.netty.util.concurrent.DefaultEventExecutor;
import io.netty.util.concurrent.EventExecutor;

/** Protocol state has one owner. Durable deployments run it on a dedicated store worker. */
final class MqttBrokerServer {
    private static final int SESSION_SAMPLE_LIMIT = 12;
    private final MqttBrokerConfig config;
    private final EventLoop loop;
    private final EventExecutor state;
    private final AtomicInteger journalConnections = new AtomicInteger();
    private final AtomicBoolean inspecting = new AtomicBoolean();
    private final AtomicLongArray outgoingPublications = new AtomicLongArray(2);
    private final long[] incomingPublications = new long[2];
    private int pendingPackets;
    private long pendingPacketBytes;
    private long admissionRejects;
    private volatile boolean unavailable;
    private MqttJournal journal;
    private final DefaultChannelGroup connections;
    private final List<Channel> bound = new ArrayList<>();
    private volatile List<Channel> listeners = List.of();
    private final Map<String, MqttConnection> clients = new HashMap<>();
    private final Map<String, MqttSession> persistentSessions = new HashMap<>();
    private long persistentSubscriptionBytes;
    private long inflightBytes;
    private long pendingDeliveries;
    private int connectedPersistent;
    final Routes qos0Routes = new Routes();
    final Routes qos1Routes = new Routes();
    private final MqttFanout fanout;

    MqttBrokerServer(MqttBrokerConfig config, EventLoop loop) {
        this.config = config;
        this.loop = loop;
        state = config.store().type().equals("journal")
                ? new DefaultEventExecutor(Thread.ofPlatform().name("approok-mqtt-journal").factory()) : loop;
        fanout = new MqttFanout(state, config.limits());
        connections = new DefaultChannelGroup(loop, true);
    }

    void start(BooleanSupplier stopping) throws Exception {
        if (stopping.getAsBoolean()) throw new CancellationException("MQTT startup cancelled");
        if (state != loop) {
            var store = MqttJournal.open(Path.of(config.store().directory()), state, this::journalFailed);
            try {
                store.recover(this, config.limits(), System.currentTimeMillis(), mqtt5Enabled());
                journal = store;
                state.execute(() -> persistentSessions.forEach(this::scheduleExpiry));
            } catch (Exception | Error failure) {
                store.close();
                throw failure;
            }
        }
        for (var listener : config.listeners()) {
            if (stopping.getAsBoolean()) throw new CancellationException("MQTT startup cancelled");
            var ip = InetAddress.getByName(listener.host());
            if (!ip.isLoopbackAddress() && !listener.allowRemoteAnonymous())
                throw new IllegalArgumentException("Remote listeners require explicit allowRemoteAnonymous in the preview");
            var tls = listener.tls() == null ? null : listener.tls().serverContext();
            var bootstrap = new ServerBootstrap().group(loop).channel(NioServerSocketChannel.class)
                    .option(ChannelOption.AUTO_READ, false)
                    .childOption(ChannelOption.TCP_NODELAY, true)
                    .childHandler(new ChannelInitializer<SocketChannel>() {
                        @Override protected void initChannel(SocketChannel channel) {
                            if (unavailable || connections.size() >= config.limits().maxConnections()) {
                                channel.close();
                                return;
                            }
                            connections.add(channel);
                            var pipeline = channel.pipeline();
                            if (tls != null) pipeline.addLast("tls", tls.newHandler(channel.alloc()));
                            if (mqtt5Enabled()) pipeline.addLast("connect-properties",
                                    new Mqtt5ConnectProperties(config.limits().maxPacketBytes()));
                            pipeline.addLast("decoder", new MqttDecoder(config.limits().maxPacketBytes(), 65535, true));
                            if (mqtt5Enabled()) pipeline.addLast("connect-once", new Mqtt5ConnectProperties.SingleConnect());
                            pipeline.addLast("encoder", MqttEncoder.INSTANCE);
                            pipeline.addLast("deadline", new ReadTimeoutHandler(10, TimeUnit.SECONDS));
                            var mqtt = new MqttConnection(MqttBrokerServer.this, config.limits());
                            if (state == loop) pipeline.addLast("mqtt", mqtt);
                            else {
                                // Count until the worker has handled removal, including connections closed during slow disk I/O.
                                if (journalConnections.incrementAndGet() > config.limits().maxConnections()) {
                                    journalConnections.decrementAndGet();
                                    channel.close();
                                    return;
                                }
                                pipeline.addLast("journal-admission", new MqttJournalAdmission(MqttBrokerServer.this));
                                pipeline.addLast(state, "mqtt", mqtt);
                            }
                        }
                    });
            var channel = bootstrap.bind(ip, listener.port()).sync().channel();
            bound.add(channel);
        }
        loop.submit(() -> {
            if (stopping.getAsBoolean()) throw new CancellationException("MQTT startup cancelled");
            bound.forEach(channel -> channel.config().setAutoRead(true));
            listeners = List.copyOf(bound);
        }).sync();
    }

    boolean isListening() {
        var current = listeners;
        return !unavailable && !current.isEmpty() && current.stream().allMatch(Channel::isActive);
    }

    List<InetSocketAddress> addresses() {
        return listeners.stream().map(channel -> (InetSocketAddress) channel.localAddress()).toList();
    }

    long droppedFanoutPublications() { return fanout.droppedPublications(); }

    void inspect(String nodeId, EventBusMessage request) {
        if (!inspecting.compareAndSet(false, true)) {
            request.replyFail("MQTT inspection is busy");
            return;
        }
        try {
            state.execute(() -> {
                try {
                    var response = snapshot(nodeId).toBuffer();
                    try {
                        request.replySuccess(response);
                    } finally {
                        response.release();
                    }
                } catch (RuntimeException failure) {
                    if (!request.isTerminated()) request.replyFail("MQTT inspection could not complete");
                } finally {
                    inspecting.set(false);
                }
            });
        } catch (RejectedExecutionException stopped) {
            inspecting.set(false);
            request.replyFail("MQTT broker has stopped");
        }
    }

    private JsonObject snapshot(String nodeId) {
        var endpoints = new ArrayList<JsonObject>();
        var activeListeners = listeners;
        for (int i = 0; i < Math.min(16, activeListeners.size()); i++) {
            var address = (InetSocketAddress) activeListeners.get(i).localAddress();
            endpoints.add(new JsonObject().put("host", address.getHostString()).put("port", address.getPort())
                    .put("tls", config.listeners().get(i).tls() != null));
        }
        var sessions = new ArrayList<JsonObject>();
        for (var entry : persistentSessions.entrySet()) {
            if (sessions.size() == SESSION_SAMPLE_LIMIT) break;
            sessions.add(describeSession(entry.getKey(), entry.getValue(), true));
        }
        int scanned = 0;
        for (var entry : clients.entrySet()) {
            if (sessions.size() == SESSION_SAMPLE_LIMIT || scanned++ == 2 * SESSION_SAMPLE_LIMIT) break;
            if (!persistentSessions.containsKey(entry.getKey()))
                sessions.add(describeSession(entry.getKey(), entry.getValue().session(), false));
        }
        int offline = persistentSessions.size() - connectedPersistent;
        return new JsonObject().put("version", 1).put("nodeId", nodeId).put("observedAt", System.currentTimeMillis())
                .put("accepting", isListening()).put("store", config.store().type())
                .put("connected", clients.size()).put("offline", offline)
                .put("pending", pendingDeliveries).put("inflightBytes", inflightBytes)
                .put("maxInflightBytes", config.limits().maxInflightBytesTotal())
                .put("rejectedPackets", rejectedPackets()).put("droppedQos0", droppedFanoutPublications())
                .put("receivedQos0", incomingPublications[0]).put("receivedQos1", incomingPublications[1])
                .put("writtenQos0", outgoingPublications.get(0)).put("writtenQos1", outgoingPublications.get(1))
                .put("listeners", endpoints).put("listenerCount", activeListeners.size())
                .put("sessions", sessions).put("sessionCount", clients.size() + offline);
    }

    private static JsonObject describeSession(String id, MqttSession session, boolean persistent) {
        String displayId = id.length() <= 120 ? id : id.substring(0, 120) + "…";
        return new JsonObject().put("clientId", displayId).put("connected", session.connected())
                .put("persistent", persistent).put("pending", session.pending().size());
    }

    void publicationWritten(int qos) { outgoingPublications.incrementAndGet(qos); }

    void close() {
        stopAdmission();
        listeners = List.of();
        for (var listener : bound) listener.close().syncUninterruptibly();
        try (var store = journal) {
            try {
                connections.close().syncUninterruptibly();
            } finally {
                try {
                    state.submit(() -> {
                        fanout.close();
                        try {
                            // The channel close future can complete before the worker sees channelInactive.
                            new ArrayList<>(clients.values()).forEach(MqttConnection::endSessionOnShutdown);
                            if (store != null) store.finish();
                        } finally {
                            persistentSessions.values().forEach(MqttSession::discard);
                            persistentSessions.clear();
                        }
                    }).syncUninterruptibly();
                } finally {
                    if (state != loop) state.shutdownGracefully(0, 5, TimeUnit.SECONDS).syncUninterruptibly();
                }
            }
        }
    }

    record Attachment(MqttSession session, boolean present) {}

    MqttJournal journal() { return journal; }

    long journalRevision() { return journal == null ? 0 : journal.revision(); }

    boolean journalPending(long revision) { return journal != null && journal.pending(revision); }

    void afterJournalCommit(Runnable response) {
        if (journal == null) response.run();
        else journal.afterCommit(response);
    }

    void flushJournal() {
        if (journal != null) journal.flush();
    }

    private void journalFailed(SQLException cause) {
        stopAdmission();
        state.execute(fanout::close);
        System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR, "MQTT journal failed; closing listeners", cause);
        bound.forEach(Channel::close);
        connections.close();
    }

    void stopAdmission() { unavailable = true; }
    boolean unavailable() { return unavailable; }
    boolean usesJournalWorker() { return state != loop; }
    void releaseJournalConnection() { journalConnections.decrementAndGet(); }

    synchronized boolean admitPacket(int bytes) {
        if (unavailable) return false;
        if (pendingPackets >= config.limits().maxPendingFanoutJobs()
                || bytes > config.limits().maxPendingFanoutBytes() - pendingPacketBytes) {
            admissionRejects++;
            return false;
        }
        pendingPackets++;
        pendingPacketBytes += bytes;
        return true;
    }

    private synchronized long rejectedPackets() { return admissionRejects; }

    synchronized void releasePacket(int bytes) {
        pendingPackets--;
        pendingPacketBytes -= bytes;
    }

    MqttSession storedSession(String client) { return persistentSessions.get(client); }

    void restoreSession(String client, long expirySeconds, long deadline) {
        if (persistentSessions.size() >= config.limits().maxPersistentSessions())
            throw new IllegalStateException("Recovered session count exceeds MQTT limit");
        var session = new MqttSession(this, config.limits(), client);
        session.updateExpiry(expirySeconds, deadline);
        persistentSessions.put(client, session);
    }

    boolean mqtt5Enabled() { return config.protocols().contains("5"); }

    Attachment attach(String id, boolean clean, MqttConnection connection) {
        return attach(id, clean, clean ? 0 : MqttSession.NO_EXPIRY, connection, false);
    }

    Attachment attachMqtt5(String id, boolean cleanStart, long expirySeconds, MqttConnection connection) {
        return attach(id, cleanStart, expirySeconds, connection, true);
    }

    private Attachment attach(String id, boolean cleanStart, long expirySeconds, MqttConnection connection,
                              boolean resumeActiveTransient) {
        var existing = persistentSessions.get(id);
        if (existing != null && existing.expired(System.currentTimeMillis())) {
            removePersistentSession(id, existing);
            existing = null;
        }
        var previous = clients.get(id);
        var previousSession = previous == null ? null : previous.session();
        var session = cleanStart ? null : existing;
        if (session == null && !cleanStart && resumeActiveTransient) session = previousSession;
        boolean present = session != null;
        if (expirySeconds != 0 && existing == null
                && persistentSessions.size() >= config.limits().maxPersistentSessions()) return null;
        boolean promoted = present && expirySeconds != 0 && !session.retained();
        if (promoted && !session.retain(id, expirySeconds)) return null;

        if (previous != null) previous.replaced();
        if (previousSession != null && previousSession != session && previousSession != existing)
            previousSession.discard();
        if (existing != null && existing != session) removePersistentSession(id, existing);

        if (session == null) {
            session = new MqttSession(this, config.limits(), expirySeconds == 0 ? null : id);
            if (session.retained() && journal != null) journal.createSession(id, expirySeconds);
        } else if (session.retained() && !promoted && journal != null
                && (session.expirySeconds() != expirySeconds || session.expiresAt() != 0)) {
            journal.updateSessionExpiry(id, expirySeconds, 0);
        }
        session.updateExpiry(expirySeconds, 0);
        if (session.retained()) {
            persistentSessions.put(id, session);
            connectedPersistent++;
        }
        clients.put(id, connection);
        session.attach(connection);
        return new Attachment(session, present);
    }

    void detach(String id, MqttConnection connection, MqttSession session, boolean takeover, Long expiryOverride) {
        if (!clients.remove(id, connection)) return;
        if (persistentSessions.get(id) != session) {
            if (!takeover) session.discard();
            return;
        }
        connectedPersistent--;
        if (takeover || (journal != null && journal.failed())) return;
        long seconds = expiryOverride == null ? session.expirySeconds() : expiryOverride;
        if (seconds == 0) {
            removePersistentSession(id, session);
        } else if (seconds != MqttSession.NO_EXPIRY) {
            long deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(seconds);
            if (journal != null) journal.updateSessionExpiry(id, seconds, deadline);
            session.updateExpiry(seconds, deadline);
            scheduleExpiry(id, session);
        } else if (session.expirySeconds() != seconds) {
            if (journal != null) journal.updateSessionExpiry(id, seconds, 0);
            session.updateExpiry(seconds, 0);
        }
    }

    private void scheduleExpiry(String id, MqttSession session) {
        if (session.expiresAt() == 0 || unavailable) return;
        long delay = Math.max(0, session.expiresAt() - System.currentTimeMillis());
        session.expiration(state.schedule(() -> {
            if (unavailable || session.connected() || persistentSessions.get(id) != session) return;
            if (session.expired(System.currentTimeMillis())) removePersistentSession(id, session);
            else scheduleExpiry(id, session);
        }, delay, TimeUnit.MILLISECONDS));
    }

    private void removePersistentSession(String id, MqttSession session) {
        if (journal != null && !journal.failed()) journal.deleteSession(id);
        persistentSessions.remove(id, session);
        session.discard();
    }

    /** A queued publication keeps the immutable recipient list in effect when it arrived. */
    static final class Routes {
        private final Map<String, List<MqttFanout.Subscriber>> topics = new HashMap<>();

        List<MqttFanout.Subscriber> subscribers(String topic) {
            return topics.getOrDefault(topic, List.of());
        }

        void setSubscribed(String topic, MqttFanout.Subscriber subscriber, boolean subscribed) {
            var updated = new ArrayList<>(subscribers(topic));
            if (subscribed) updated.add(subscriber);
            else updated.remove(subscriber);
            if (updated.isEmpty()) topics.remove(topic);
            else topics.put(topic, List.copyOf(updated));
        }
    }

    void publish(MqttPublishMessage message, int bytes, Consumer<Boolean> completion) {
        incomingPublications[message.fixedHeader().qosLevel().value()]++;
        var routes = message.fixedHeader().qosLevel() == MqttQoS.AT_LEAST_ONCE ? qos1Routes : qos0Routes;
        fanout.offer(message, bytes, routes.subscribers(message.variableHeader().topicName()), completion);
    }

    static long subscriptionBytes(String topic) {
        return 256L + (long) Character.BYTES * topic.length();
    }

    boolean reservePersistentSubscription(String topic) {
        return reservePersistentSubscriptionBytes(subscriptionBytes(topic));
    }

    boolean reservePersistentSubscriptionBytes(long bytes) {
        if (bytes > config.limits().maxPersistentSubscriptionBytesTotal() - persistentSubscriptionBytes) return false;
        persistentSubscriptionBytes += bytes;
        return true;
    }

    void releasePersistentSubscription(String topic) {
        releasePersistentSubscriptionBytes(subscriptionBytes(topic));
    }

    void releasePersistentSubscriptionBytes(long bytes) {
        persistentSubscriptionBytes -= bytes;
    }

    boolean reserveInflight(int bytes) {
        if (bytes > config.limits().maxInflightBytesTotal() - inflightBytes) return false;
        inflightBytes += bytes;
        pendingDeliveries++;
        return true;
    }

    void releaseInflight(int bytes) {
        inflightBytes -= bytes;
        pendingDeliveries--;
    }
}
