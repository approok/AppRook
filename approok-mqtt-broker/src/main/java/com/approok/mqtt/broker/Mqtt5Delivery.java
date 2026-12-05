package com.approok.mqtt.broker;

import static io.netty.handler.codec.mqtt.MqttProperties.*;

import io.netty.handler.codec.mqtt.MqttProperties;
import io.netty.handler.codec.mqtt.MqttPubReplyMessageVariableHeader;
import io.netty.handler.codec.mqtt.MqttPublishMessage;
import io.netty.handler.codec.mqtt.MqttQoS;
import io.netty.handler.codec.mqtt.MqttReasonCodes;
import io.netty.handler.codec.mqtt.MqttReasonCodes.Disconnect;
import io.netty.handler.codec.mqtt.MqttSubscribeMessage;

/** Packet checks for the MQTT 5 exact-topic delivery profile. */
final class Mqtt5Delivery {
    private Mqtt5Delivery() {}

    static Disconnect publishError(MqttPublishMessage message) {
        var header = message.fixedHeader();
        if (header.qosLevel() == MqttQoS.EXACTLY_ONCE) return Disconnect.QOS_NOT_SUPPORTED;
        if (header.isRetain()) return Disconnect.RETAIN_NOT_SUPPORTED;
        if (header.qosLevel() == MqttQoS.AT_MOST_ONCE && header.isDup()) return Disconnect.PROTOCOL_ERROR;
        var properties = message.variableHeader().properties();
        if (properties.getProperty(TOPIC_ALIAS) != null) return Disconnect.TOPIC_ALIAS_INVALID;
        if (!MqttConnection.exactTopic(message.variableHeader().topicName())) return Disconnect.TOPIC_NAME_INVALID;
        return properties.isEmpty() ? null : Disconnect.IMPLEMENTATION_SPECIFIC_ERROR;
    }

    static Disconnect subscribeError(MqttSubscribeMessage message) {
        var properties = message.idAndPropertiesVariableHeader().properties();
        if (properties.getProperty(SUBSCRIPTION_IDENTIFIER) != null)
            return Disconnect.SUBSCRIPTION_IDENTIFIERS_NOT_SUPPORTED;
        if (!onlyUserProperties(properties)) return Disconnect.PROTOCOL_ERROR;
        for (var subscription : message.payload().topicSubscriptions()) {
            String filter = subscription.topicFilter();
            if (filter.startsWith("$share/")) return Disconnect.SHARED_SUBSCRIPTIONS_NOT_SUPPORTED;
            if (filter.indexOf('#') >= 0 || filter.indexOf('+') >= 0)
                return Disconnect.WILDCARD_SUBSCRIPTIONS_NOT_SUPPORTED;
        }
        return null;
    }

    static boolean onlyUserProperties(MqttProperties properties) {
        for (var property : properties.listAll()) {
            if (property.propertyId() != USER_PROPERTY) return false;
        }
        return true;
    }

    static boolean validPubAck(MqttPubReplyMessageVariableHeader header) {
        try {
            if (MqttReasonCodes.PubAck.valueOf(header.reasonCode()) == null) return false;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
        for (var property : header.properties().listAll()) {
            int id = property.propertyId();
            if (id != REASON_STRING && id != USER_PROPERTY) return false;
        }
        return true;
    }
}
