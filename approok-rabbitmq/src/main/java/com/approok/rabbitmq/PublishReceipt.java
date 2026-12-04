package com.approok.rabbitmq;

/**
 * Broker confirmation of a routed publication. Consumer processing completes independently.
 *
 * @param messageId the identifier attached to the message, when supplied
 * @param exchange the broker exchange name
 * @param routingKey the routing key for the message
 */
public record PublishReceipt(String messageId, String exchange, String routingKey) {}
