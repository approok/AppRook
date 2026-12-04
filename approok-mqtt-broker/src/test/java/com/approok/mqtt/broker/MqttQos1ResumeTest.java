package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;

import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;

/** MQTT 3.1.1 wire acceptance; the subscriber controls when the PUBACK is sent. */
class MqttQos1ResumeTest {
    private static final String TOPIC = "plant/line-1";
    private static final String CLIENT_ID = "line-controller";

    @Test void resumesUnacknowledgedDeliveryWithOriginalPacketIdAndClearsItAfterPuback() throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var broker = new MqttBrokerApplication("qos1-resume", config);
        broker.setMqttBrokerConfig(MqttBrokerConfig.of(new JsonObject("{\"listeners\":[{\"port\":0}]}")));
        var started = new CompletableFuture<Void>();
        try {
            broker.deploy(result -> {
                if (result.failed()) started.completeExceptionally(result.cause()); else started.complete(null);
            });
            started.get(10, SECONDS);
            int port = broker.listenerAddresses().getFirst().getPort();
            byte[] payload = {0, 23, (byte) 0xff};
            final int deliveredId;
            try (Peer publisher = new Peer(port)) {
                publisher.connect("sensor", true, false);
                try (Peer subscriber = new Peer(port)) {
                    subscriber.connect(CLIENT_ID, false, false);
                    subscriber.subscribe();
                    publisher.publishAndExpectAck(40001, payload);
                    deliveredId = subscriber.expectPublish(false, payload);
                    // No PUBACK and no MQTT DISCONNECT before the TCP socket closes.
                }
                try (Peer resumed = new Peer(port)) {
                    resumed.connect(CLIENT_ID, false, true);
                    assertEquals(deliveredId, resumed.expectPublish(true, payload), "retransmitted Packet Identifier");
                    resumed.puback(deliveredId);
                    resumed.pingBarrier();
                }
                try (Peer resumedAgain = new Peer(port)) {
                    resumedAgain.connect(CLIENT_ID, false, true);
                    resumedAgain.pingBarrier();
                    byte[] next = {7, 0, 31};
                    publisher.publishAndExpectAck(40002, next);
                    int nextId = resumedAgain.expectPublish(false, next);
                    resumedAgain.puback(nextId);
                    resumedAgain.pingBarrier();
                }
            }
        } finally {
            var stopped = new CompletableFuture<Void>();
            broker.stopApplication(result -> {
                if (result.failed()) stopped.completeExceptionally(result.cause()); else stopped.complete(null);
            });
            stopped.get(10, SECONDS);
        }
    }

    static final class Peer implements AutoCloseable {
        final Socket socket;
        final DataOutputStream out;
        final DataInputStream in;
        final String topic;

        Peer(int port) throws IOException {
            this(port, TOPIC);
        }

        Peer(int port, String topic) throws IOException {
            this.topic = topic;
            socket = new Socket("127.0.0.1", port);
            socket.setSoTimeout(5000);
            socket.setTcpNoDelay(true);
            out = new DataOutputStream(socket.getOutputStream());
            in = new DataInputStream(socket.getInputStream());
        }

        void connect(String id, boolean clean, boolean present) throws IOException {
            var bytes = new ByteArrayOutputStream();
            var body = new DataOutputStream(bytes);
            body.writeUTF("MQTT");
            body.writeByte(4);
            body.writeByte(clean ? 2 : 0);
            body.writeShort(30);
            body.writeUTF(id);
            send(0x10, bytes.toByteArray());
            expectHeader(0x20, 2);
            int flags = in.readUnsignedByte();
            assertEquals(0, in.readUnsignedByte(), "CONNACK return code for " + id + " cleanSession=" + clean);
            assertEquals(present ? 1 : 0, flags, "CONNACK Session Present");
        }

        void subscribe() throws IOException {
            subscribe(1);
        }

        void subscribe(int qos) throws IOException {
            subscribeExpectingCode(qos, qos);
        }

        void subscribeExpectingCode(int qos, int expectedCode) throws IOException {
            var bytes = new ByteArrayOutputStream();
            var body = new DataOutputStream(bytes);
            body.writeShort(17);
            body.writeUTF(topic);
            body.writeByte(qos);
            send(0x82, bytes.toByteArray());
            expectHeader(0x90, 3);
            assertEquals(17, in.readUnsignedShort());
            assertEquals(expectedCode, in.readUnsignedByte(), "SUBACK return code");
        }

        void unsubscribe() throws IOException {
            var bytes = new ByteArrayOutputStream();
            var body = new DataOutputStream(bytes);
            body.writeShort(18);
            body.writeUTF(topic);
            send(0xa2, bytes.toByteArray());
            expectHeader(0xb0, 2);
            assertEquals(18, in.readUnsignedShort(), "UNSUBACK Packet Identifier");
        }

        void publishAndExpectAck(int publisherId, byte[] payload) throws IOException {
            publish(publisherId, payload);
            expectHeader(0x40, 2);
            assertEquals(publisherId, in.readUnsignedShort(), "publisher PUBACK");
        }

        void publish(int publisherId, byte[] payload) throws IOException {
            sendPublish(0x32, publisherId, payload);
        }

        void publishAtMostOnce(byte[] payload) throws IOException {
            sendPublish(0x30, 0, payload);
        }

        private void sendPublish(int header, int publisherId, byte[] payload) throws IOException {
            var bytes = new ByteArrayOutputStream();
            var body = new DataOutputStream(bytes);
            body.writeUTF(topic);
            if (header == 0x32) body.writeShort(publisherId);
            body.write(payload);
            send(header, bytes.toByteArray());
        }

        int expectPublish(boolean duplicate, byte[] payload) throws IOException {
            expectHeader(duplicate ? 0x3a : 0x32, 4 + topic.getBytes(StandardCharsets.UTF_8).length + payload.length);
            assertEquals(topic, in.readUTF());
            int id = in.readUnsignedShort();
            assertNotEquals(0, id, "subscriber Packet Identifier");
            assertArrayEquals(payload, in.readNBytes(payload.length));
            return id;
        }

        void puback(int id) throws IOException {
            send(0x40, new byte[]{(byte)(id >>> 8), (byte)id});
        }

        void pingBarrier() throws IOException {
            send(0xc0, new byte[0]);
            expectHeader(0xd0, 0);
        }

        void expectAtMostOnce(byte[] payload) throws IOException {
            expectHeader(0x30, 2 + topic.getBytes(StandardCharsets.UTF_8).length + payload.length);
            assertEquals(topic, in.readUTF());
            assertArrayEquals(payload, in.readNBytes(payload.length));
        }

        void disconnectAndAwaitClose() throws IOException {
            send(0xe0, new byte[0]);
            assertEquals(-1, in.read(), "broker processed DISCONNECT");
        }

        // These deliberately small test packets have one-byte Remaining Lengths.
        void send(int type, byte[] body) throws IOException {
            assertTrue(body.length < 128);
            out.writeByte(type);
            out.writeByte(body.length);
            out.write(body);
            out.flush();
        }

        void expectHeader(int type, int length) throws IOException {
            assertEquals(type, in.readUnsignedByte(), "fixed header (type, DUP, QoS, RETAIN)");
            assertEquals(length, in.readUnsignedByte(), "remaining length");
        }

        @Override public void close() throws IOException { socket.close(); }
    }
}
