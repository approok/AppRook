package com.approok.mqtt.broker;

import static org.junit.jupiter.api.Assertions.*;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.approok.core.eventbus.EventBus;
import com.approok.core.json.JsonObject;
import com.approok.mqtt.broker.MqttQos1ResumeTest.Peer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MqttQos1OfflineTest {
    private MqttBrokerApplication broker;

    private int start(String limits) throws Exception {
        broker = MqttBrokerTest.application(MqttBrokerConfig.of(new JsonObject(
                "{\"listeners\":[{\"port\":0}],\"limits\":" + limits + "}")));
        MqttBrokerTest.deploy(broker);
        return broker.listenerAddresses().getFirst().getPort();
    }

    @AfterEach void stop() throws Exception {
        if (broker != null) MqttBrokerTest.stop(broker);
    }

    @Test void replaysInflightThenFirstDeliversOfflinePublicationsInOrder() throws Exception {
        int port = start("{}");
        byte[] inflight = {0, 10};
        var offline = List.of(new byte[]{1, -1}, new byte[]{2, 0}, new byte[]{3, 42});
        try (var publisher = new Peer(port)) {
            publisher.connect("sensor", true, false);
            int originalId;
            try (var subscriber = new Peer(port)) {
                subscriber.connect("controller", false, false);
                subscriber.subscribe();
                publisher.publishAndExpectAck(40000, inflight);
                originalId = subscriber.expectPublish(false, inflight);
                subscriber.disconnectAndAwaitClose(); // The inflight delivery has no subscriber PUBACK.
            }
            for (int i = 0; i < offline.size(); i++) publisher.publishAndExpectAck(40001 + i, offline.get(i));
            var queued = inspect();
            assertEquals(1, queued.getInteger("connected"));
            assertEquals(1, queued.getInteger("offline"));
            assertEquals(4L, queued.getLong("pending"));
            assertEquals(4L, queued.getLong("receivedQos1"));
            assertEquals(2, queued.getJsonArray("sessions").size());
            try (var resumed = new Peer(port)) {
                resumed.connect("controller", false, true);
                assertEquals(originalId, resumed.expectPublish(true, inflight));
                var ids = new ArrayList<Integer>();
                ids.add(originalId);
                for (byte[] payload : offline) ids.add(resumed.expectPublish(false, payload));
                assertEquals(ids.size(), new HashSet<>(ids).size(), "outstanding identifiers must be distinct");
                for (int id : ids) resumed.puback(id);
                resumed.pingBarrier();
                var drained = inspect();
                assertEquals(0L, drained.getLong("pending"));
                assertEquals(0, drained.getInteger("offline"));
                resumed.disconnectAndAwaitClose();
            }
            try (var again = new Peer(port)) {
                again.connect("controller", false, true);
                again.pingBarrier();
                byte[] live = {4, 17};
                publisher.publishAndExpectAck(40004, live);
                again.puback(again.expectPublish(false, live));
                again.pingBarrier();
            }
        }
    }

    private JsonObject inspect() throws Exception {
        var result = new CompletableFuture<JsonObject>();
        broker.eventBus().requestNoneQueue(EventBus.mqttBrokerInspectionTopic(broker.id()), new JsonObject(), reply -> {
            try {
                if (reply.failed()) result.completeExceptionally(reply.cause());
                else result.complete(reply.getBodyAsJsonObject());
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result.get(5, SECONDS);
    }

    // A one-byte payload on "plant/line-1" costs 19 MQTT wire bytes at QoS 1.
    @ParameterizedTest @CsvSource({"2,4096", "32,38"})
    void fullOfflineQueuePreservesAcceptedMessagesAndWithholdsPuback(int count, long bytes) throws Exception {
        int port = start("{\"maxInflightPerSession\":" + count + ",\"maxInflightBytesTotal\":" + bytes + "}");
        try (var subscriber = new Peer(port)) {
            subscriber.connect("controller", false, false);
            subscriber.subscribe();
            subscriber.disconnectAndAwaitClose();
        }
        byte[] first = {1}, second = {2}, third = {3};
        try (var publisher = new Peer(port)) {
            publisher.connect("sensor", true, false);
            publisher.publishAndExpectAck(40100, first);
            publisher.publishAndExpectAck(40101, second);
            publisher.publish(40102, third);
            assertEquals(-1, publisher.in.read(), "capacity exhausted: EOF before any PUBACK");
        }
        try (var resumed = new Peer(port); var retry = new Peer(port)) {
            resumed.connect("controller", false, true);
            resumed.puback(resumed.expectPublish(false, first));
            resumed.puback(resumed.expectPublish(false, second));
            resumed.pingBarrier();
            retry.connect("sensor", true, false);
            retry.publishAndExpectAck(40102, third);
            resumed.puback(resumed.expectPublish(false, third));
            resumed.pingBarrier();
        }
    }

    @Test void cleanStartDiscardsOfflineQueueAndReleasesSharedBytesForADifferentTopic() throws Exception {
        int port = start("{\"maxInflightBytesTotal\":19}");
        try (var a = new Peer(port); var b = new Peer(port, "plant/line-2"); var pubA = new Peer(port)) {
            a.connect("a", false, false);
            a.subscribe();
            a.disconnectAndAwaitClose();
            b.connect("b", false, false);
            b.subscribe();
            b.disconnectAndAwaitClose();
            pubA.connect("sensor-a", true, false);
            pubA.publishAndExpectAck(51, new byte[]{1});
            try (var pubB = new Peer(port, "plant/line-2")) {
                pubB.connect("sensor-b", true, false);
                pubB.publish(52, new byte[]{2});
                assertEquals(-1, pubB.in.read(), "another offline session owns the byte budget");
            }
            try (var clean = new Peer(port)) {
                clean.connect("a", true, false);
                clean.pingBarrier();
                clean.disconnectAndAwaitClose();
            }
            try (var pubB = new Peer(port, "plant/line-2"); var resumedB = new Peer(port, "plant/line-2")) {
                pubB.connect("sensor-b", true, false);
                pubB.publishAndExpectAck(52, new byte[]{2});
                resumedB.connect("b", false, true);
                resumedB.puback(resumedB.expectPublish(false, new byte[]{2}));
                resumedB.pingBarrier();
            }
            try (var freshA = new Peer(port)) {
                freshA.connect("a", false, false);
                pubA.publishAndExpectAck(53, new byte[]{3});
                freshA.pingBarrier(); // The old subscription was discarded too.
            }
        }
    }

    @Test void offlineSubscriptionsDoNotConsumeLiveQos0FanoutBudget() throws Exception {
        int port = start("{\"maxPendingFanoutBytes\":20}");
        try (var offline = new Peer(port); var live = new Peer(port); var publisher = new Peer(port)) {
            offline.connect("offline", false, false);
            offline.subscribe();
            offline.disconnectAndAwaitClose();
            live.connect("live", true, false);
            live.subscribe();
            publisher.connect("sensor", true, false);
            byte[] payload = {42}; // 17 bytes on the wire; only the live recipient fits the fan-out budget.
            publisher.publishAtMostOnce(payload);
            live.expectAtMostOnce(payload);
            try (var resumed = new Peer(port)) {
                resumed.connect("offline", false, true);
                resumed.pingBarrier();
            }
        }
    }

    @Test void replacingSubscriptionGrantKeepsOnlyOneRouteAfterResume() throws Exception {
        int port = start("{}");
        try (var publisher = new Peer(port)) {
            publisher.connect("sensor", true, false);
            try (var subscriber = new Peer(port)) {
                subscriber.connect("controller", false, false);
                subscriber.subscribe(0);
                publisher.publishAndExpectAck(61, new byte[]{1});
                subscriber.expectAtMostOnce(new byte[]{1});
                subscriber.subscribe(1);
                subscriber.disconnectAndAwaitClose();
            }
            publisher.publishAndExpectAck(62, new byte[]{2});
            try (var resumed = new Peer(port)) {
                resumed.connect("controller", false, true);
                resumed.puback(resumed.expectPublish(false, new byte[]{2}));
                resumed.subscribe(0);
                publisher.publishAndExpectAck(63, new byte[]{3});
                resumed.expectAtMostOnce(new byte[]{3});
                resumed.pingBarrier();
            }
        }
    }

    @Test void persistentSubscriptionBudgetSurvivesDetachAndReleasesOnUnsubscribeOrCleanStart() throws Exception {
        // Exactly one binding for a twelve-character topic fits: 256 + 2 * 12.
        int port = start("{\"maxPersistentSubscriptionBytesTotal\":280}");
        try (var a = new Peer(port); var b = new Peer(port, "plant/line-2")) {
            a.connect("a", false, false);
            a.subscribe();
            a.disconnectAndAwaitClose();
            b.connect("b", false, false);
            b.subscribeExpectingCode(1, 0x80);
            try (var resumedA = new Peer(port)) {
                resumedA.connect("a", false, true);
                resumedA.subscribe(0);
                resumedA.subscribe(1); // Changing the grant reuses the original credit.
                b.subscribeExpectingCode(1, 0x80);
                resumedA.unsubscribe();
                b.subscribe();
                b.disconnectAndAwaitClose();
                resumedA.subscribeExpectingCode(1, 0x80);
                try (var cleanB = new Peer(port)) {
                    cleanB.connect("b", true, false);
                    cleanB.pingBarrier();
                }
                try (var oversized = new Peer(port, "plant/line-22")) {
                    oversized.connect("long-topic", false, false);
                    oversized.subscribeExpectingCode(1, 0x80);
                }
                resumedA.subscribe(); // Refusal of the longer topic consumed no credit.
            }
        }
    }
}
