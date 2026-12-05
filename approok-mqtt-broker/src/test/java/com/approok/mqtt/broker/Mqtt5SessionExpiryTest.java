package com.approok.mqtt.broker;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.concurrent.TimeUnit;

import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class Mqtt5SessionExpiryTest {
    @TempDir Path temporary;
    private static final String CLIENT = "mqtt5-persistent";
    private static final String TOPIC = "device/commands";

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void reconnectResumesSubscriptionsAndQosOneDelivery(boolean journal) throws Exception {
        var app = MqttBrokerTest.application(config(journal));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            byte[] inflight = {1, 3, 5};
            byte[] offline = {2, 4, 6};
            int originalId;
            try (var publisher = legacyPublisher(port); var subscriber = peer(port)) {
                connect(subscriber, CLIENT, true, 60L, false);
                subscribe(subscriber);
                publisher.publishAndExpectAck(100, inflight);
                originalId = expectPublish(subscriber, false, inflight);
                // Await broker-side detachment without acknowledging the first publish.
                subscriber.disconnectAndAwaitClose();
                publisher.publishAndExpectAck(101, offline);
            }
            try (var resumed = peer(port)) {
                connect(resumed, CLIENT, false, 60L, true);
                assertEquals(originalId, expectPublish(resumed, true, inflight));
                resumed.puback(originalId);
                resumed.puback(expectPublish(resumed, false, offline));
                resumed.pingBarrier();
                resumed.disconnectAndAwaitClose();
            }
            try (var resumed = peer(port); var publisher = legacyPublisher(port)) {
                connect(resumed, CLIENT, false, 60L, true);
                resumed.pingBarrier();
                publisher.publishAndExpectAck(102, new byte[]{7});
                resumed.puback(expectPublish(resumed, false, new byte[]{7}));
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void omittedExpiryEndsResumedSessionAndCleanStartDiscardsStoredState(boolean journal) throws Exception {
        var app = MqttBrokerTest.application(config(journal));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var durable = peer(port)) {
                connect(durable, CLIENT, true, 0xffff_ffffL, false);
                subscribe(durable);
                durable.disconnectAndAwaitClose();
            }
            try (var transientResume = peer(port); var publisher = legacyPublisher(port)) {
                connect(transientResume, CLIENT, false, null, true);
                publisher.publishAndExpectAck(55, new byte[]{1});
                transientResume.puback(expectPublish(transientResume, false, new byte[]{1}));
                transientResume.disconnectAndAwaitClose();
            }
            try (var fresh = peer(port); var publisher = legacyPublisher(port)) {
                connect(fresh, CLIENT, false, 60L, false);
                publisher.publishAndExpectAck(56, new byte[]{2});
                fresh.pingBarrier();
                subscribe(fresh);
                fresh.disconnectAndAwaitClose();
                publisher.publishAndExpectAck(57, new byte[]{3});
            }
            try (var restarted = peer(port); var publisher = legacyPublisher(port)) {
                connect(restarted, CLIENT, true, 60L, false);
                publisher.publishAndExpectAck(58, new byte[]{4});
                restarted.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void finiteIntervalStartsAtDisconnectAndReleasesTheSessionQuota(boolean journal) throws Exception {
        var app = MqttBrokerTest.application(config(journal, 1));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var subscriber = peer(port); var publisher = legacyPublisher(port)) {
                connect(subscriber, CLIENT, true, 1L, false);
                subscribe(subscriber);
                Thread.sleep(1050);
                publisher.publishAndExpectAck(90, new byte[]{9});
                subscriber.puback(expectPublish(subscriber, false, new byte[]{9}));
                try (var rejected = peer(port)) {
                    sendConnect(rejected, "second", true, 60L, null);
                    readConnAck(rejected, 0x97, false);
                    assertEquals(-1, rejected.in.read());
                }
                subscriber.disconnectAndAwaitClose();
            }
            long maximumWait = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            for (;;) {
                try (var candidate = peer(port)) {
                    sendConnect(candidate, "second", true, 60L, null);
                    int result = readConnAck(candidate, null, false);
                    if (result == 0) {
                        overrideExpiryAndDisconnect(candidate, 0);
                        break;
                    }
                    assertEquals(0x97, result);
                    assertEquals(-1, candidate.in.read());
                }
                assertTrue(System.nanoTime() < maximumWait, "expired session did not free quota");
                Thread.sleep(25);
            }
            try (var expired = peer(port)) {
                connect(expired, CLIENT, false, 60L, false);
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void journalRestoresLiveDeadlinesAndDropsExpiredRowsBeforeRecoveryQuotaChecks() throws Exception {
        var app = MqttBrokerTest.application(config(true));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            byte[] offline = {6, 7, 8};
            try (var retained = peer(port); var shortened = peer(port); var publisher = legacyPublisher(port)) {
                connect(retained, CLIENT, true, 60L, false);
                subscribe(retained);
                connect(shortened, "shortened-on-disconnect", true, 60L, false);
                subscribe(shortened);
                retained.disconnectAndAwaitClose();
                overrideExpiryAndDisconnect(shortened, 1);
                publisher.publishAndExpectAck(505, offline);
            }

            MqttBrokerTest.stop(app);
            Thread.sleep(1050);
            app = MqttBrokerTest.application(config(true, 1));
            MqttBrokerTest.deploy(app);
            port = app.listenerAddresses().getFirst().getPort();
            try (var restored = peer(port)) {
                connect(restored, CLIENT, false, 60L, true);
                restored.puback(expectPublish(restored, false, offline));
                restored.pingBarrier();
                overrideExpiryAndDisconnect(restored, 0);
            }

            MqttBrokerTest.stop(app);
            app = MqttBrokerTest.application(config(true, 1));
            MqttBrokerTest.deploy(app);
            port = app.listenerAddresses().getFirst().getPort();
            try (var expired = peer(port)) {
                connect(expired, CLIENT, false, 60L, false);
                overrideExpiryAndDisconnect(expired, 0);
            }
            try (var expired = peer(port)) {
                connect(expired, "shortened-on-disconnect", false, 60L, false);
                expired.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void takeoverRetainsPendingDeliveriesAndHonorsTheNewReceiveMaximum() throws Exception {
        var app = MqttBrokerTest.application(config(true));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var original = peer(port); var resumed = peer(port); var publisher = legacyPublisher(port)) {
                connect(original, CLIENT, true, 0L, false);
                subscribe(original);
                byte[] first = {11};
                byte[] second = {22};
                publisher.publishAndExpectAck(101, first);
                publisher.publishAndExpectAck(102, second);
                int firstId = expectPublish(original, false, first);
                int secondId = expectPublish(original, false, second);
                sendConnect(resumed, CLIENT, false, 60L, 1);
                readConnAck(resumed, 0, true);
                original.expectHeader(0xe0, 2);
                assertArrayEquals(new byte[]{(byte) 0x8e, 0}, original.in.readNBytes(2));
                assertEquals(-1, original.in.read());

                assertEquals(firstId, expectPublish(resumed, true, first));
                resumed.puback(secondId); // This ID was sent only on the superseded connection.
                resumed.pingBarrier();
                resumed.puback(firstId);
                assertEquals(secondId, expectPublish(resumed, true, second));
                resumed.puback(secondId);
                resumed.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void rejectsDuplicateDisconnectExpiryAndRetainsTheOriginalSession() throws Exception {
        var app = MqttBrokerTest.application(config(true));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var subscriber = peer(port)) {
                connect(subscriber, CLIENT, true, 60L, false);
                subscribe(subscriber);
                subscriber.send(0xe0, new byte[]{0, 10, 0x11, 0, 0, 0, 60, 0x11, 0, 0, 0, 0});
                subscriber.expectHeader(0xe0, 2);
                assertArrayEquals(new byte[]{(byte) 0x82, 0}, subscriber.in.readNBytes(2));
                assertEquals(-1, subscriber.in.read());
            }
            try (var resumed = peer(port); var publisher = legacyPublisher(port)) {
                connect(resumed, CLIENT, false, 60L, true);
                publisher.publishAndExpectAck(915, new byte[]{8});
                resumed.puback(expectPublish(resumed, false, new byte[]{8}));
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void onlyMqtt5UpgradesTheJournalAndActiveExpiryBlocksDowngrade() throws Exception {
        var legacyProfile = config(true, null, false);
        var mqtt5Profile = config(true);
        var app = MqttBrokerTest.application(legacyProfile);
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            byte[] pending = {7, 8};
            try (var legacy = peer(port); var publisher = legacyPublisher(port)) {
                legacy.connect(CLIENT, false, false);
                legacy.subscribe();
                legacy.disconnectAndAwaitClose();
                publisher.publishAndExpectAck(705, pending);
            }
            MqttBrokerTest.stop(app);
            assertEquals(1, journalVersion(), "the 3.1.1-only profile retains the legacy format");

            app = MqttBrokerTest.application(mqtt5Profile);
            MqttBrokerTest.deploy(app);
            port = app.listenerAddresses().getFirst().getPort();
            try (var finite = peer(port)) {
                connect(finite, "finite", true, 86_400L, false);
                finite.disconnectAndAwaitClose();
            }
            MqttBrokerTest.stop(app);
            assertEquals(2, journalVersion());

            app = MqttBrokerTest.application(legacyProfile);
            MqttBrokerTest.deploy(app);
            MqttBrokerTest.stop(app);
            assertEquals(2, journalVersion(), "downgrade cannot turn a finite session into an unbounded one");

            app = MqttBrokerTest.application(mqtt5Profile);
            MqttBrokerTest.deploy(app);
            try (var finite = peer(app.listenerAddresses().getFirst().getPort())) {
                connect(finite, "finite", false, 86_400L, true);
                overrideExpiryAndDisconnect(finite, 0);
            }
            MqttBrokerTest.stop(app);

            app = MqttBrokerTest.application(legacyProfile);
            MqttBrokerTest.deploy(app);
            try (var legacy = peer(app.listenerAddresses().getFirst().getPort())) {
                legacy.connect(CLIENT, false, true);
                legacy.puback(legacy.expectPublish(false, pending));
                legacy.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
        assertEquals(1, journalVersion(), "the 3.1.1-only profile restores the old format without losing legacy state");
    }

    private int journalVersion() throws Exception {
        String url = "jdbc:sqlite:" + temporary.resolve("journal/broker.db").toUri().toASCIIString();
        try (var database = DriverManager.getConnection(url); var sql = database.createStatement();
             var version = sql.executeQuery("PRAGMA user_version")) {
            assertTrue(version.next());
            return version.getInt(1);
        }
    }

    private static void overrideExpiryAndDisconnect(MqttQos1ResumeTest.Peer peer, long seconds) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var body = new DataOutputStream(bytes);
        body.writeByte(0);
        body.writeByte(5);
        body.writeByte(0x11);
        body.writeInt((int) seconds);
        peer.send(0xe0, bytes.toByteArray());
        assertEquals(-1, peer.in.read(), "broker processed DISCONNECT expiry override");
    }

    private MqttBrokerConfig config(boolean journal) {
        return config(journal, null);
    }

    private MqttBrokerConfig config(boolean journal, Integer maxPersistentSessions) {
        return config(journal, maxPersistentSessions, true);
    }

    private MqttBrokerConfig config(boolean journal, Integer maxPersistentSessions, boolean mqtt5) {
        var settings = new JsonObject("""
                {"protocols":["3.1.1","5"],"listeners":[{"port":0}]}
                """);
        if (!mqtt5) settings.remove("protocols");
        if (journal) settings.put("store", new JsonObject().put("type", "journal")
                .put("directory", temporary.resolve("journal").toString()));
        if (maxPersistentSessions != null) {
            settings.put("limits", new JsonObject().put("maxPersistentSessions", maxPersistentSessions));
        }
        return MqttBrokerConfig.of(settings);
    }

    static MqttQos1ResumeTest.Peer peer(int port) throws IOException {
        return new MqttQos1ResumeTest.Peer(port, TOPIC);
    }

    static MqttQos1ResumeTest.Peer legacyPublisher(int port) throws IOException {
        var publisher = peer(port);
        try {
            publisher.connect("legacy-publisher", true, false);
            return publisher;
        } catch (IOException | RuntimeException | Error failure) {
            try { publisher.close(); } catch (IOException closeError) { failure.addSuppressed(closeError); }
            throw failure;
        }
    }

    static void connect(MqttQos1ResumeTest.Peer peer, String id, boolean cleanStart, Long expiry,
                                boolean present) throws IOException {
        sendConnect(peer, id, cleanStart, expiry, null);
        readConnAck(peer, 0, present);
    }

    private static void sendConnect(MqttQos1ResumeTest.Peer peer, String id, boolean cleanStart, Long expiry,
                                    Integer receiveMaximum) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var body = new DataOutputStream(bytes);
        body.writeUTF("MQTT");
        body.writeByte(5);
        body.writeByte(cleanStart ? 2 : 0);
        body.writeShort(0);
        body.writeByte((expiry == null ? 0 : 5) + (receiveMaximum == null ? 0 : 3));
        if (expiry != null) {
            body.writeByte(0x11);
            body.writeInt(expiry.intValue());
        }
        if (receiveMaximum != null) {
            body.writeByte(0x21);
            body.writeShort(receiveMaximum);
        }
        body.writeUTF(id);
        peer.send(0x10, bytes.toByteArray());
    }

    private static int readConnAck(MqttQos1ResumeTest.Peer peer, Integer expectedReason,
                                   boolean present) throws IOException {
        assertEquals(0x20, peer.in.readUnsignedByte(), "CONNACK packet");
        int remaining = peer.in.readUnsignedByte();
        int flags = peer.in.readUnsignedByte();
        int reason = peer.in.readUnsignedByte();
        if (expectedReason != null) assertEquals(expectedReason, reason, "MQTT 5 CONNACK reason code");
        assertEquals(present ? 1 : 0, flags, "CONNACK Session Present");
        assertEquals(remaining - 3, peer.in.readUnsignedByte());
        assertEquals(remaining - 3, peer.in.readNBytes(remaining - 3).length);
        return reason;
    }

    static void subscribe(MqttQos1ResumeTest.Peer peer) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var body = new DataOutputStream(bytes);
        body.writeShort(17);
        body.writeByte(0);
        body.writeUTF(TOPIC);
        body.writeByte(1);
        peer.send(0x82, bytes.toByteArray());
        peer.expectHeader(0x90, 4);
        assertArrayEquals(new byte[]{0, 17, 0, 1}, peer.in.readNBytes(4));
    }

    static void unsubscribe(MqttQos1ResumeTest.Peer peer) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var body = new DataOutputStream(bytes);
        body.writeShort(18);
        body.writeByte(0);
        body.writeUTF(TOPIC);
        peer.send(0xa2, bytes.toByteArray());
        peer.expectHeader(0xb0, 4);
        assertArrayEquals(new byte[]{0, 18, 0, 0}, peer.in.readNBytes(4));
    }

    static int expectPublish(MqttQos1ResumeTest.Peer peer, boolean duplicate, byte[] expected) throws IOException {
        peer.expectHeader(duplicate ? 0x3a : 0x32, 5 + TOPIC.length() + expected.length);
        assertEquals(TOPIC, peer.in.readUTF());
        int packetId = peer.in.readUnsignedShort();
        assertNotEquals(0, packetId);
        assertEquals(0, peer.in.readUnsignedByte(), "MQTT 5 PUBLISH property length");
        assertArrayEquals(expected, peer.in.readNBytes(expected.length));
        return packetId;
    }
}
