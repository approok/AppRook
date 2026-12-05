package com.approok.mqtt.broker;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.Socket;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;

import com.approok.core.json.JsonObject;
import com.hivemq.client.mqtt.mqtt5.Mqtt5Client;
import com.hivemq.client.mqtt.mqtt5.message.connect.connack.Mqtt5ConnAckReasonCode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class Mqtt5HandshakeTest {
    @TempDir Path temporary;
    private static final Map<Integer, Integer> CAPABILITIES =
            Map.of(0x24, 0, 0x25, 0, 0x27, 4096, 0x28, 0, 0x29, 0, 0x2a, 0);

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void cleanStartConnectsAndPingsOverTcp(boolean journal) throws Exception {
        var app = app(journal);
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var socket = socket(port)) {
                // Repeated User Properties are legal and make the property and packet lengths multi-byte.
                var properties = new ByteArrayOutputStream();
                try (var out = new DataOutputStream(properties)) {
                    out.write(bytes("110000000027ffffffff"));
                    for (int n = 0; n < 2; n++) {
                        out.writeByte(0x26);
                        out.writeUTF("tag");
                        out.writeUTF("x".repeat(60));
                    }
                }
                var connect = connect(5, 2, "mqtt5-wire", properties.toByteArray());
                var output = socket.getOutputStream();
                output.write(connect, 0, 2);
                output.write(connect, 2, connect.length - 2);
                output.flush();
                var input = new DataInputStream(socket.getInputStream());
                assertEquals(CAPABILITIES, connAck(input, 0));

                output.write(bytes("c000"));
                assertArrayEquals(bytes("d000"), input.readNBytes(2), "PINGRESP");
                output.write(bytes("e000"));
                assertEquals(-1, input.read(), "normal DISCONNECT closes the socket");
            }
            try (var socket = socket(port)) {
                socket.getOutputStream().write(connect(4, 2, "legacy", new byte[0]));
                assertArrayEquals(bytes("20020000"), socket.getInputStream().readNBytes(4));
                socket.getOutputStream().write(bytes("c000"));
                assertArrayEquals(bytes("d000"), socket.getInputStream().readNBytes(2));
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void rejectsDisconnectSessionExpiryIncrease() throws Exception {
        var app = app(true);
        try {
            MqttBrokerTest.deploy(app);
            try (var socket = socket(app.listenerAddresses().getFirst().getPort())) {
                socket.getOutputStream().write(connect(5, 2, "cannot-extend-session", bytes("1100000000")));
                var input = new DataInputStream(socket.getInputStream());
                assertEquals(CAPABILITIES, connAck(input, 0));
                socket.getOutputStream().write(bytes("e00700051100000001"));
                assertArrayEquals(bytes("e0028200"), input.readNBytes(4), "MQTT 5 Protocol Error");
                assertEquals(-1, input.read());
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void independentHiveMqClientConnectsAndDisconnects() throws Exception {
        var app = app(false);
        try {
            MqttBrokerTest.deploy(app);
            var client = Mqtt5Client.builder().identifier("hivemq-v5").serverHost("127.0.0.1")
                    .serverPort(app.listenerAddresses().getFirst().getPort()).buildAsync();
            try {
                var ack = client.connectWith().cleanStart(true).sessionExpiryInterval(0).send().get(5, SECONDS);
                assertEquals(Mqtt5ConnAckReasonCode.SUCCESS, ack.getReasonCode());
                assertFalse(ack.isSessionPresent());
            } finally {
                if (client.getState().isConnected()) client.disconnect().get(5, SECONDS);
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @ParameterizedTest @CsvSource({
            "11000000001100000000, 130", // Duplicate Session Expiry Interval
            "210000, 130",               // Receive Maximum zero
            "2700000000, 130",           // Maximum Packet Size zero
            "230001, 130",               // Topic Alias is a PUBLISH property
            "1702, 130",                 // Request Problem Information outside 0/1
            "16000161, 130",             // Authentication Data without Authentication Method
            "15000161, 140",             // Unsupported Authentication Method
            "1100000001, 131",           // Session expiry beyond this preview
            "2700000013, 131"            // Client cap permits refusal but not the success CONNACK
    })
    void refusesInvalidOrUnsupportedConnectProperties(String properties, int reason) throws Exception {
        var app = app(false);
        try {
            MqttBrokerTest.deploy(app);
            try (var socket = socket(app.listenerAddresses().getFirst().getPort())) {
                socket.getOutputStream().write(connect(5, 2, "mqtt5-invalid", bytes(properties)));
                var input = new DataInputStream(socket.getInputStream());
                assertTrue(connAck(input, reason).isEmpty());
                assertEquals(-1, input.read());
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void rejectsOverlongRemainingLengthAndMalformedConnectFlags() throws Exception {
        var app = app(false);
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            byte[] duplicate = connect(5, 2, "overlong", bytes("11000000001100000000"));
            var overlong = new ByteArrayOutputStream();
            overlong.write(duplicate[0]);
            overlong.write(duplicate[1] | 128);
            overlong.write(0);
            overlong.write(duplicate, 2, duplicate.length - 2);
            for (byte[] invalid : new byte[][]{overlong.toByteArray(), connect(5, 0x22, "flags", new byte[0])}) {
                try (var socket = socket(port)) {
                    socket.getOutputStream().write(invalid);
                    var input = new DataInputStream(socket.getInputStream());
                    assertTrue(connAck(input, 0x82).isEmpty());
                    assertEquals(-1, input.read());
                }
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void secondConnectCannotChangeTheVersionOrTakeOverAnotherSession() throws Exception {
        var app = app(true);
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var occupied = new MqttQos1ResumeTest.Peer(port); var socket = socket(port)) {
                occupied.connect("target-id", false, false);
                var packets = new ByteArrayOutputStream();
                packets.write(connect(5, 2, "first-id", new byte[0]));
                packets.write(connect(4, 2, "target-id", new byte[0]));
                socket.getOutputStream().write(packets.toByteArray());
                var input = new DataInputStream(socket.getInputStream());
                int first = input.read();
                if (first != -1) {
                    assertEquals(0x20, first);
                    assertEquals(CAPABILITIES, connAckBody(input, 0));
                    assertEquals(-1, input.read());
                }
                occupied.pingBarrier();
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void closesWhenEvenTheFailureConnAckExceedsTheClientLimit() throws Exception {
        var app = app(false);
        try {
            MqttBrokerTest.deploy(app);
            try (var socket = socket(app.listenerAddresses().getFirst().getPort())) {
                socket.getOutputStream().write(connect(5, 2, "tiny-limit", bytes("2700000004")));
                assertEquals(-1, socket.getInputStream().read());
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void defaultProfileRefusesMqtt5() throws Exception {
        var app = MqttBrokerTest.application(MqttBrokerConfig.of(new JsonObject("{\"listeners\":[{\"port\":0}]}")));
        try {
            MqttBrokerTest.deploy(app);
            try (var socket = socket(app.listenerAddresses().getFirst().getPort())) {
                socket.getOutputStream().write(connect(5, 2, "default-v5", new byte[0]));
                var input = new DataInputStream(socket.getInputStream());
                assertTrue(connAck(input, 0x84).isEmpty());
                assertEquals(-1, input.read());
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void cleanStartDiscardsPreviousJournalSessionOnTheSameClientId() throws Exception {
        var app = app(true);
        try {
            MqttBrokerTest.deploy(app);
            int port = app.listenerAddresses().getFirst().getPort();
            try (var previous = new MqttQos1ResumeTest.Peer(port); var replacement = socket(port)) {
                previous.connect("reused-id", false, false);
                previous.subscribe();
                replacement.getOutputStream().write(connect(5, 2, "reused-id", new byte[0]));
                assertEquals(CAPABILITIES, connAck(new DataInputStream(replacement.getInputStream()), 0));
                assertEquals(-1, previous.in.read());
                try (var legacy = new MqttQos1ResumeTest.Peer(port)) {
                    legacy.connect("reused-id", false, false);
                    legacy.pingBarrier();
                }
                var input = replacement.getInputStream();
                assertArrayEquals(bytes("e0028e00"), input.readNBytes(4), "MQTT 5 Session Taken Over");
                assertEquals(-1, input.read());
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    @Test void rejectsApplicationPacketsDuringTheConnectionPreview() throws Exception {
        var app = app(false);
        try {
            MqttBrokerTest.deploy(app);
            try (var socket = socket(app.listenerAddresses().getFirst().getPort())) {
                socket.getOutputStream().write(connect(5, 2, "handshake-only", new byte[0]));
                var input = new DataInputStream(socket.getInputStream());
                assertEquals(CAPABILITIES, connAck(input, 0));
                socket.getOutputStream().write(bytes("300400016100"));
                assertArrayEquals(bytes("e0028300"), input.readNBytes(4));
                assertEquals(-1, input.read());
            }
        } finally {
            MqttBrokerTest.stop(app);
        }
    }

    private MqttBrokerApplication app(boolean journal) {
        var json = new JsonObject("""
                {"protocols":["3.1.1","5"],"listeners":[{"port":0}],"limits":{"maxPacketBytes":4096}}
                """);
        if (journal) json.put("store", new JsonObject().put("type", "journal")
                .put("directory", temporary.resolve("journal").toString()));
        return MqttBrokerTest.application(MqttBrokerConfig.of(json));
    }

    private static Socket socket(int port) throws Exception {
        var socket = new Socket("127.0.0.1", port);
        socket.setSoTimeout(5000);
        return socket;
    }

    private static Map<Integer, Integer> connAck(DataInputStream input, int reason) throws Exception {
        assertEquals(0x20, input.readUnsignedByte(), "CONNACK packet");
        return connAckBody(input, reason);
    }

    private static Map<Integer, Integer> connAckBody(DataInputStream input, int reason) throws Exception {
        int remaining = input.readUnsignedByte();
        assertEquals(0, input.readUnsignedByte(), "Session Present");
        assertEquals(reason, input.readUnsignedByte(), "MQTT 5 CONNACK reason code");
        assertEquals(remaining - 3, input.readUnsignedByte(), "MQTT 5 CONNACK property length");
        var capabilities = new HashMap<Integer, Integer>();
        for (int left = remaining - 3; left > 0;) {
            int property = input.readUnsignedByte();
            int value = property == 0x27 ? input.readInt() : input.readUnsignedByte();
            assertNull(capabilities.put(property, value), "duplicate CONNACK property");
            left -= property == 0x27 ? 5 : 2;
        }
        return capabilities;
    }

    private static byte[] connect(int version, int flags, String clientId, byte[] properties) throws Exception {
        var body = new ByteArrayOutputStream();
        try (var packet = new DataOutputStream(body)) {
            packet.writeUTF("MQTT");
            packet.writeByte(version);
            packet.writeByte(flags);
            packet.writeShort(0);
            if (version == 5) {
                writeVariableInteger(packet, properties.length);
                packet.write(properties);
            }
            packet.writeUTF(clientId);
        }
        var frame = new ByteArrayOutputStream();
        try (var wire = new DataOutputStream(frame)) {
            wire.writeByte(0x10);
            writeVariableInteger(wire, body.size());
            body.writeTo(wire);
        }
        return frame.toByteArray();
    }

    private static void writeVariableInteger(DataOutputStream output, int value) throws Exception {
        do {
            int digit = value & 127;
            value >>>= 7;
            output.writeByte(value > 0 ? digit | 128 : digit);
        } while (value > 0);
    }

    private static byte[] bytes(String hex) { return HexFormat.of().parseHex(hex); }
}
