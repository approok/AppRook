package com.approok.mqtt.broker;

import static io.netty.handler.codec.mqtt.MqttConnectReturnCode.*;
import static io.netty.handler.codec.mqtt.MqttProperties.*;

import io.netty.buffer.ByteBufUtil;
import io.netty.handler.codec.mqtt.MqttConnAckMessage;
import io.netty.handler.codec.mqtt.MqttConnectMessage;
import io.netty.handler.codec.mqtt.MqttConnectReturnCode;
import io.netty.handler.codec.mqtt.MqttMessageBuilders;
import io.netty.handler.codec.mqtt.MqttProperties;

/** MQTT 5 negotiation for the opt-in exact-topic profile. */
final class Mqtt5Handshake {
    // Fixed header, ACK flags, reason, property length, five byte properties and one four-byte property.
    static final int SUCCESS_PACKET_BYTES = 20;
    static final int REFUSAL_PACKET_BYTES = 5;

    private Mqtt5Handshake() {}

    static MqttConnectReturnCode validate(MqttConnectMessage connect, boolean invalidProperties) {
        var header = connect.variableHeader();
        var properties = header.properties();
        var authenticationMethod = properties.getProperty(AUTHENTICATION_METHOD);
        if (invalidProperties || (!header.isWillFlag() && (header.isWillRetain() || header.willQos() != 0))
                || receiveMaximum(properties) == 0
                || maximumPacketSize(properties) == 0
                || integer(properties, REQUEST_PROBLEM_INFORMATION, 1) > 1
                || integer(properties, REQUEST_RESPONSE_INFORMATION, 0) > 1
                || (authenticationMethod == null && properties.getProperty(AUTHENTICATION_DATA) != null)) {
            return CONNECTION_REFUSED_PROTOCOL_ERROR;
        }
        if (authenticationMethod != null) return CONNECTION_REFUSED_BAD_AUTHENTICATION_METHOD;
        if (header.hasUserName() || header.hasPassword()) return CONNECTION_REFUSED_NOT_AUTHORIZED_5;
        if (connect.payload().clientIdentifier().isEmpty()) return CONNECTION_REFUSED_CLIENT_IDENTIFIER_NOT_VALID;
        if (header.isWillFlag() && header.isWillRetain()) return CONNECTION_REFUSED_RETAIN_NOT_SUPPORTED;
        if (header.isWillFlag() && header.willQos() > 1) return CONNECTION_REFUSED_QOS_NOT_SUPPORTED;
        if (header.isWillFlag() || maximumPacketSize(properties) < SUCCESS_PACKET_BYTES) {
            return CONNECTION_REFUSED_IMPLEMENTATION_SPECIFIC;
        }
        return CONNECTION_ACCEPTED;
    }

    static int receiveMaximum(MqttProperties properties) {
        return integer(properties, RECEIVE_MAXIMUM, 65535);
    }

    static long sessionExpiry(MqttProperties properties) {
        return Integer.toUnsignedLong(integer(properties, SESSION_EXPIRY_INTERVAL, 0));
    }

    static boolean validDisconnectProperties(MqttProperties properties, int remainingLength) {
        if (remainingLength < 2) return properties.isEmpty();
        int bytes = 0;
        for (var property : properties.listAll()) {
            switch (property.propertyId()) {
                case SESSION_EXPIRY_INTERVAL -> bytes += 5;
                case REASON_STRING, SERVER_REFERENCE ->
                    bytes += 3 + ByteBufUtil.utf8Bytes(((MqttProperties.StringProperty) property).value());
                case USER_PROPERTY -> {
                    for (var pair : ((MqttProperties.UserProperties) property).value()) {
                        bytes += 5 + ByteBufUtil.utf8Bytes(pair.key) + ByteBufUtil.utf8Bytes(pair.value);
                    }
                }
                default -> { return false; }
            }
        }
        // Netty collapses singleton duplicates. Each collapsed occurrence leaves extra bytes on the wire.
        int lengthBytes = 1;
        for (int remaining = bytes; remaining >= 128; remaining /= 128) lengthBytes++;
        return remainingLength == 1 + lengthBytes + bytes;
    }

    static long maximumPacketSize(MqttProperties properties) {
        return Integer.toUnsignedLong(integer(properties, MAXIMUM_PACKET_SIZE, -1));
    }

    private static int integer(MqttProperties properties, int id, int defaultValue) {
        var property = (MqttProperties.IntegerProperty) properties.getProperty(id);
        return property == null ? defaultValue : property.value();
    }

    static MqttConnAckMessage accepted(int maxPacketBytes, boolean sessionPresent) {
        var properties = new MqttProperties();
        properties.add(new MqttProperties.IntegerProperty(MAXIMUM_QOS, 1));
        for (int id : new int[]{RETAIN_AVAILABLE, WILDCARD_SUBSCRIPTION_AVAILABLE,
                SUBSCRIPTION_IDENTIFIER_AVAILABLE, SHARED_SUBSCRIPTION_AVAILABLE}) {
            properties.add(new MqttProperties.IntegerProperty(id, 0));
        }
        properties.add(new MqttProperties.IntegerProperty(MAXIMUM_PACKET_SIZE, maxPacketBytes));
        return MqttMessageBuilders.connAck().returnCode(CONNECTION_ACCEPTED).sessionPresent(sessionPresent)
                .properties(properties).build();
    }
}
