package com.approok.mqtt;

import com.approok.core.json.JsonObject;

/**
 * Wraps an incoming MQTT message with the broker's delivery metadata.
 *
 * @param topic the topic on which the message arrived
 * @param qos the MQTT quality-of-service level
 * @param retained whether the delivery is marked retained
 * @param message the immutable message payload
 */
public record MqttDelivery(String topic, int qos, boolean retained, MqttMessage message) {
    /**
     * {@return a copy of the delivered bytes}
     */
    public byte[] payload() {
        return message.payload();
    }

    /**
     * Decodes the delivered bytes as a UTF-8 JSON object.
     *
     * @return a new object parsed from the payload
     */
    public JsonObject json() {
        return message.json();
    }
}
