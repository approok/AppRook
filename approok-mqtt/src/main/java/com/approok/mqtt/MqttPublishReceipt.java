package com.approok.mqtt;

import java.util.OptionalInt;

/**
 * QoS 1 confirms PUBACK. QoS 0 confirms a local write.
 *
 * @param topic the event bus topic
 * @param qos the MQTT quality-of-service level
 * @param brokerConfirmed whether the broker confirmed the publish
 * @param reasonCode the MQTT acknowledgement reason code, when supplied
 */
public record MqttPublishReceipt(String topic, int qos, boolean brokerConfirmed, OptionalInt reasonCode) {}
