package com.approok.mqtt.broker;

import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import io.netty.buffer.Unpooled;
import io.netty.handler.codec.mqtt.*;
import io.netty.util.concurrent.ScheduledFuture;

/** Subscription and outbound handshake state for one Client ID, confined to the broker loop. */
final class MqttSession {
    private final MqttBrokerServer broker;
    private final MqttBrokerConfig.Limits limits;
    static final long NO_EXPIRY = 0xffff_ffffL;

    private String persistentId;
    private long expirySeconds;
    private long expiresAt;
    private ScheduledFuture<?> expiration;
    private final Map<String, Subscription> subscriptions = new HashMap<>();
    private final Map<Integer, Delivery> pending = new LinkedHashMap<>();
    private MqttConnection owner;
    private boolean discarded;
    private int lastId;

    MqttSession(MqttBrokerServer broker, MqttBrokerConfig.Limits limits, String persistentId) {
        this.broker = broker;
        this.limits = limits;
        this.persistentId = persistentId;
        expirySeconds = persistentId == null ? 0 : NO_EXPIRY;
    }

    boolean retained() { return persistentId != null; }
    long expirySeconds() { return expirySeconds; }
    long expiresAt() { return expiresAt; }
    boolean expired(long now) { return expiresAt != 0 && expiresAt <= now; }

    void updateExpiry(long seconds, long deadline) {
        cancelExpiration();
        expirySeconds = seconds;
        expiresAt = deadline;
    }

    void expiration(ScheduledFuture<?> timer) { expiration = timer; }

    private void cancelExpiration() {
        if (expiration == null) return;
        expiration.cancel(false);
        expiration = null;
    }

    boolean retain(String clientId, long seconds) {
        long metadataBytes = 0;
        for (String topic : subscriptions.keySet()) metadataBytes += MqttBrokerServer.subscriptionBytes(topic);
        if (!broker.reservePersistentSubscriptionBytes(metadataBytes)) return false;
        try {
            var journal = broker.journal();
            if (journal != null) {
                // Finish any writes on the old connection before copying the pending delivery flags.
                journal.flush();
                // A crash during promotion can leave a zero-expiry row which recovery discards.
                journal.createSession(clientId, 0);
                for (var sub : subscriptions.values()) journal.subscribe(clientId, sub.topic, sub.grant);
                for (var delivery : pending.values()) {
                    journal.enqueue(clientId, delivery.id, delivery.topic, delivery.payload, delivery.bytes);
                    if (delivery.sent) journal.markSent(clientId, delivery.id);
                }
                journal.updateSessionExpiry(clientId, seconds, 0);
            }
            persistentId = clientId;
            return true;
        } catch (IllegalStateException failure) {
            broker.releasePersistentSubscriptionBytes(metadataBytes);
            throw failure;
        }
    }

    void attach(MqttConnection connection) {
        owner = connection;
        pending.values().forEach(delivery -> delivery.sentOnConnection = false);
        subscriptions.values().forEach(subscription -> subscription.routeWhileConnected(true));
    }

    void detach(MqttConnection connection) {
        if (owner != connection) return;
        owner = null;
        subscriptions.values().forEach(subscription -> subscription.routeWhileConnected(false));
    }

    void discard() {
        cancelExpiration();
        discarded = true;
        subscriptions.values().forEach(this::removeSubscription);
        subscriptions.clear();
        pending.values().forEach(this::releaseDelivery);
        pending.clear();
    }

    boolean subscribe(String topic, MqttQoS qos) {
        var existing = subscriptions.get(topic);
        if (existing != null) {
            if (existing.grant == qos) return true;
            topic = existing.topic; // Reuse the string already held by the session's map key.
        } else {
            if (subscriptions.size() >= limits.maxSubscriptionsPerSession()) return false;
            if (persistentId != null && !broker.reservePersistentSubscription(topic)) return false;
        }
        if (stored()) {
            try {
                broker.journal().subscribe(persistentId, topic, qos);
            } catch (IllegalStateException failure) {
                if (existing == null) broker.releasePersistentSubscription(topic);
                throw failure;
            }
        }
        if (existing != null) existing.setSubscribed(false);
        var subscription = new Subscription(topic, qos);
        subscriptions.put(topic, subscription);
        subscription.setSubscribed(true);
        return true;
    }

    boolean unsubscribe(String topic) {
        var removed = subscriptions.get(topic);
        if (removed == null) return false;
        if (stored()) broker.journal().unsubscribe(persistentId, topic);
        subscriptions.remove(topic);
        removeSubscription(removed);
        return true;
    }

    private void removeSubscription(Subscription subscription) {
        subscription.setSubscribed(false);
        if (persistentId != null) broker.releasePersistentSubscription(subscription.topic);
    }

    private final class Subscription implements MqttFanout.Subscriber {
        private final String topic;
        private final MqttQoS grant;

        Subscription(String topic, MqttQoS grant) {
            this.topic = topic;
            this.grant = grant;
        }

        // An effective QoS 0 delivery needs a live channel.
        void routeWhileConnected(boolean connected) {
            broker.qos0Routes.setSubscribed(topic, this, connected);
            if (grant == MqttQoS.AT_MOST_ONCE) broker.qos1Routes.setSubscribed(topic, this, connected);
        }

        // An effective QoS 1 delivery belongs to the session, across reconnects.
        void setSubscribed(boolean subscribed) {
            if (owner != null) routeWhileConnected(subscribed);
            if (grant == MqttQoS.AT_LEAST_ONCE) broker.qos1Routes.setSubscribed(topic, this, subscribed);
        }

        @Override public boolean deliver(MqttFanout.Publication publication) {
            return MqttSession.this.deliver(publication, grant);
        }
    }

    private boolean deliver(MqttFanout.Publication publication, MqttQoS grant) {
        if (broker.unavailable()) return false;
        if (discarded) return true; // A clean start ended the original target session.
        var message = publication.message;
        boolean reliable = grant == MqttQoS.AT_LEAST_ONCE && message.fixedHeader().qosLevel() == MqttQoS.AT_LEAST_ONCE;
        int bytes = owner == null ? publication.wireBytes : owner.deliveryBytes(message, reliable, publication.wireBytes);
        if (bytes == 0) return true; // The negotiated packet limit excludes this recipient.
        if (!reliable) {
            if (owner != null) owner.sendAtMostOnce(message);
            return true;
        }
        if (pending.size() >= limits.maxInflightPerSession() || !broker.reserveInflight(bytes)) return false;
        do {
            lastId = lastId % 65535 + 1;
        } while (pending.containsKey(lastId));
        var topic = message.variableHeader().topicName();
        var payload = publication.payload();
        if (stored()) {
            try {
                broker.journal().enqueue(persistentId, lastId, topic, payload, bytes);
            } catch (IllegalStateException failure) {
                broker.releaseInflight(bytes);
                throw failure;
            }
        }
        var delivery = new Delivery(lastId, topic, payload, bytes);
        pending.put(lastId, delivery);
        if (owner != null) owner.enqueue(delivery);
        return true;
    }

    Collection<Delivery> pending() { return pending.values(); }
    boolean connected() { return owner != null; }

    boolean stored() { return persistentId != null && broker.journal() != null; }

    void restoreDelivery(int id, String topic, byte[] payload, int bytes, boolean sent) {
        if (pending.size() >= limits.maxInflightPerSession() || !broker.reserveInflight(bytes))
            throw new IllegalStateException("Recovered QoS 1 deliveries exceed MQTT limits");
        var delivery = new Delivery(id, topic, payload, bytes);
        delivery.sent = sent;
        pending.put(id, delivery);
        lastId = id;
    }

    void markSending(Delivery delivery) {
        if (!delivery.sent && stored()) broker.journal().markSent(persistentId, delivery.id);
    }

    /** Returns whether this acknowledgement completed a sent delivery. */
    boolean acknowledge(int id, boolean currentConnectionOnly) {
        var delivery = pending.get(id);
        if (delivery == null || !delivery.sent || (currentConnectionOnly && !delivery.sentOnConnection)) return false;
        complete(delivery);
        return true;
    }

    void complete(Delivery delivery) {
        if (stored()) broker.journal().acknowledge(persistentId, delivery.id);
        pending.remove(delivery.id);
        releaseDelivery(delivery);
    }

    private void releaseDelivery(Delivery delivery) {
        // A scheduled write can still reference the delivery after removal from the session.
        delivery.payload = null;
        delivery.topic = null;
        broker.releaseInflight(delivery.bytes);
    }

    static final class Delivery {
        private final int id;
        private String topic;
        private byte[] payload;
        private final int bytes;
        private boolean sent;
        private boolean sentOnConnection;

        Delivery(int id, String topic, byte[] payload, int bytes) {
            this.id = id;
            this.topic = topic;
            this.payload = payload;
            this.bytes = bytes;
        }

        boolean hasPayload() { return payload != null; }
        String topic() { return topic; }
        int payloadBytes() { return payload.length; }

        MqttPublishMessage nextPacket() {
            var header = new MqttFixedHeader(MqttMessageType.PUBLISH, sent, MqttQoS.AT_LEAST_ONCE, false, 0);
            sent = true;
            sentOnConnection = true;
            return new MqttPublishMessage(header, new MqttPublishVariableHeader(topic, id), Unpooled.wrappedBuffer(payload));
        }
    }
}
