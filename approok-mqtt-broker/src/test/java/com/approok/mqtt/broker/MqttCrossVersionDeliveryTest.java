package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;

import com.approok.core.json.JsonObject;
import com.hivemq.client.mqtt.MqttGlobalPublishFilter;
import com.hivemq.client.mqtt.datatypes.MqttQos;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import org.eclipse.paho.client.mqttv3.MqttClient;
import org.eclipse.paho.client.mqttv3.MqttConnectOptions;
import org.eclipse.paho.client.mqttv3.MqttMessage;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MqttCrossVersionDeliveryTest {
    @TempDir Path temporary;

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void exchangesQosZeroAndOneWithIndependentClients(boolean journal) throws Exception {
        var settings = new JsonObject("""
                {"protocols":["3.1.1","5"],"listeners":[{"port":0}]}
                """);
        if (journal) settings.put("store", new JsonObject().put("type", "journal")
                .put("directory", temporary.resolve("journal").toString()));
        var app = MqttBrokerTest.application(MqttBrokerConfig.of(settings));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            var mqtt5 = Mqtt5Client.builder().identifier("v5-bridge").serverHost("127.0.0.1").serverPort(port)
                    .buildBlocking();
            var mqtt3 = new MqttClient("tcp://127.0.0.1:" + port, "v3-bridge", new MemoryPersistence());
            mqtt3.setTimeToWait(5000);
            var options = new MqttConnectOptions();
            options.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
            options.setConnectionTimeout(5);
            try {
                mqtt3.connect(options);
                mqtt5.connect();
                try (var incoming5 = mqtt5.publishes(MqttGlobalPublishFilter.ALL)) {
                    for (int level = 0; level <= 1; level++) {
                        var qos = level == 0 ? MqttQos.AT_MOST_ONCE : MqttQos.AT_LEAST_ONCE;
                        String to5 = "bridge/to-five/" + level;
                        var subAck = mqtt5.subscribeWith().topicFilter(to5).qos(qos).send();
                        assertEquals(level, subAck.getReasonCodes().getFirst().getCode(), "MQTT 5 SUBACK grant");
                        for (int sent = 0; sent <= 1; sent++) {
                            byte[] from3 = {0, (byte) 0xff, (byte) level, (byte) sent};
                            mqtt3.publish(to5, from3, sent, false);
                            var on5 = incoming5.receive(5, SECONDS).orElseThrow();
                            assertEquals(to5, on5.getTopic().toString());
                            assertEquals(Math.min(sent, level), on5.getQos().getCode());
                            assertArrayEquals(from3, on5.getPayloadAsBytes());
                            assertFalse(on5.isRetain());
                        }
                        mqtt5.unsubscribeWith().topicFilter(to5).send();

                        String to3 = "bridge/to-three/" + level;
                        var incoming3 = new LinkedBlockingQueue<MqttMessage>();
                        mqtt3.subscribe(to3, level, (topic, message) -> incoming3.add(message));
                        for (int sent = 0; sent <= 1; sent++) {
                            byte[] from5 = {1, (byte) 0xfe, (byte) level, (byte) sent};
                            var publishQos = sent == 0 ? MqttQos.AT_MOST_ONCE : MqttQos.AT_LEAST_ONCE;
                            mqtt5.publishWith().topic(to3).qos(publishQos).payload(from5).send();
                            var on3 = incoming3.poll(5, SECONDS);
                            assertNotNull(on3);
                            assertEquals(Math.min(sent, level), on3.getQos());
                            assertArrayEquals(from5, on3.getPayload());
                            assertFalse(on3.isRetained());
                        }
                        mqtt3.unsubscribe(to3);
                    }
                }
            } finally {
                if (mqtt3.isConnected()) mqtt3.disconnect();
                mqtt3.close();
                if (mqtt5.getState().isConnected()) mqtt5.disconnect();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }


    @Test void qosOneFromV5SurvivesJournalRestartForAnOfflineLegacySubscriber() throws Exception {
        var settings = new JsonObject("""
                {"protocols":["3.1.1","5"],"listeners":[{"port":0}]}
                """).put("store", new JsonObject().put("type", "journal")
                .put("directory", temporary.resolve("offline-cross-version").toString()));
        var config = MqttBrokerConfig.of(settings);
        var app = MqttBrokerTest.application(config);
        String topic = "journal/incoming";
        var payload = new byte[]{3, 0, (byte) 0xff};
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var legacy = new MqttQos1ResumeTest.Peer(port, topic)) {
                legacy.connect("legacy-offline", false, false);
                legacy.subscribe();
                legacy.disconnectAndAwaitClose();
            }
            var publisher = Mqtt5Client.builder().identifier("v5-offline-publisher")
                    .serverHost("127.0.0.1").serverPort(port).buildBlocking();
            publisher.connect();
            try {
                publisher.publishWith().topic(topic).qos(MqttQos.AT_LEAST_ONCE).payload(payload).send();
            } finally {
                if (publisher.getState().isConnected()) publisher.disconnect();
            }
            MqttBrokerTest.stop(app);
            app = MqttBrokerTest.application(config);
            MqttBrokerTest.deploy(app);
            try (var resumed = new MqttQos1ResumeTest.Peer(app.listenerAddresses().getFirst().getPort(), topic)) {
                resumed.connect("legacy-offline", false, true);
                resumed.puback(resumed.expectPublish(false, payload));
                resumed.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void receiveMaximumAndPacketSizeBoundV5Delivery() throws Exception {
        var settings = new JsonObject("""
                {"protocols":["3.1.1","5"],"listeners":[{"port":0}]}
                """);
        var app = MqttBrokerTest.application(MqttBrokerConfig.of(settings));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var subscriber = new MqttQos1ResumeTest.Peer(port, "limit");
                 var publisher = new MqttQos1ResumeTest.Peer(port, "limit")) {
                connectV5(subscriber, "v5-limited");
                publisher.connect("v3-publisher", true, false);

                var bytes = new ByteArrayOutputStream();
                var body = new DataOutputStream(bytes);
                body.writeShort(17);
                body.writeByte(0);
                body.writeUTF(subscriber.topic);
                body.writeByte(1);
                subscriber.send(0x82, bytes.toByteArray());
                subscriber.expectHeader(0x90, 4);
                assertArrayEquals(new byte[]{0, 17, 0, 1}, subscriber.in.readNBytes(4));

                publisher.publishAndExpectAck(50, new byte[30]);
                var first = new byte[]{1};
                var second = new byte[]{2};
                publisher.publishAndExpectAck(51, first);
                publisher.publishAndExpectAck(52, second);
                int firstId = expectV5Publish(subscriber, first);
                subscriber.pingBarrier();
                subscriber.send(0x40, new byte[]{(byte) (firstId >>> 8), (byte) firstId, (byte) 0x80});
                int secondId = expectV5Publish(subscriber, second);
                assertNotEquals(firstId, secondId);
                subscriber.puback(secondId);
                subscriber.pingBarrier();

                bytes.reset();
                body.writeShort(18);
                body.writeByte(0);
                body.writeUTF(subscriber.topic);
                body.writeUTF("unknown");
                subscriber.send(0xa2, bytes.toByteArray());
                subscriber.expectHeader(0xb0, 5);
                assertArrayEquals(new byte[]{0, 18, 0, 0, 0x11}, subscriber.in.readNBytes(5));
                publisher.publishAndExpectAck(53, first);
                subscriber.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }


    @Test void quotaAfterPartialFanoutClosesV5PublisherWithoutAPubAck() throws Exception {
        var settings = new JsonObject("""
                {"protocols":["3.1.1","5"],"listeners":[{"port":0}],"limits":{"maxInflightPerSession":1}}
                """).put("store", new JsonObject().put("type", "journal")
                .put("directory", temporary.resolve("partial-fanout").toString()));
        var app = MqttBrokerTest.application(MqttBrokerConfig.of(settings));
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            String topic = "quota";
            byte[] first = {1};
            byte[] partial = {2};
            try (var offline = new MqttQos1ResumeTest.Peer(port, topic)) {
                offline.connect("quota-offline", false, false);
                offline.subscribe();
                offline.disconnectAndAwaitClose();
            }
            try (var publisher = new MqttQos1ResumeTest.Peer(port, topic);
                 var live = new MqttQos1ResumeTest.Peer(port, topic)) {
                connectV5(publisher, "quota-publisher");
                publishV5(publisher, 51, first);
                publisher.expectHeader(0x40, 2);
                assertEquals(51, publisher.in.readUnsignedShort());

                live.connect("quota-live", true, false);
                live.subscribe();
                publishV5(publisher, 52, partial);
                live.puback(live.expectPublish(false, partial));
                publisher.expectHeader(0xe0, 2);
                assertArrayEquals(new byte[]{(byte) 0x97, 0}, publisher.in.readNBytes(2));
                assertEquals(-1, publisher.in.read());
            }
            try (var resumed = new MqttQos1ResumeTest.Peer(port, topic)) {
                resumed.connect("quota-offline", false, true);
                resumed.puback(resumed.expectPublish(false, first));
                resumed.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    private static void publishV5(MqttQos1ResumeTest.Peer publisher, int id, byte[] payload) throws Exception {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeUTF(publisher.topic);
        out.writeShort(id);
        out.writeByte(0);
        out.write(payload);
        publisher.send(0x32, bytes.toByteArray());
    }

    private static void connectV5(MqttQos1ResumeTest.Peer peer, String clientId) throws Exception {
        var bytes = new ByteArrayOutputStream();
        var body = new DataOutputStream(bytes);
        body.writeUTF("MQTT");
        body.writeByte(5);
        body.writeByte(2);
        body.writeShort(0);
        body.writeByte(8);
        body.write(new byte[]{0x21, 0, 1, 0x27, 0, 0, 0, 20});
        body.writeUTF(clientId);
        peer.send(0x10, bytes.toByteArray());
        peer.expectHeader(0x20, 18);
        assertEquals(0, peer.in.readUnsignedByte());
        assertEquals(0, peer.in.readUnsignedByte());
        assertEquals(15, peer.in.readUnsignedByte());
        assertEquals(15, peer.in.readNBytes(15).length);
    }

    private static int expectV5Publish(MqttQos1ResumeTest.Peer peer, byte[] payload) throws Exception {
        peer.expectHeader(0x32, 5 + peer.topic.length() + payload.length);
        assertEquals(peer.topic, peer.in.readUTF());
        int packetId = peer.in.readUnsignedShort();
        assertNotEquals(0, packetId);
        assertEquals(0, peer.in.readUnsignedByte(), "PUBLISH property length");
        assertArrayEquals(payload, peer.in.readNBytes(payload.length));
        return packetId;
    }
}
