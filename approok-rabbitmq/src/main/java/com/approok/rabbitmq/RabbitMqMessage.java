package com.approok.rabbitmq;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;

import com.approok.core.json.JsonObject;

/**
 * Persistent outgoing payload. Reuse the message ID when retrying the same business operation.
 *
 * @param messageId the identifier attached to the message, when supplied
 * @param body the encoded body
 * @param contentType the media type of the message body, when provided
 * @param headers the message headers
 */
public record RabbitMqMessage(String messageId, byte[] body, String contentType, Map<String, String> headers) {
    /**
     * Validates the outgoing metadata and copies the payload and headers.
     *
     * @param messageId the identifier attached to the message, when supplied
     * @param body the encoded body
     * @param contentType the media type of the message body, when provided
     * @param headers the message headers
     * @throws IllegalArgumentException if metadata is invalid or a reserved header is supplied
     */
    public RabbitMqMessage {
        RabbitMqConfig.shortString(messageId, "messageId", false);
        if (contentType != null) {
            RabbitMqConfig.shortString(contentType, "contentType", false);
        }
        body = Objects.requireNonNull(body, "body").clone();
        headers = Map.copyOf(headers);
        headers.keySet().forEach(name -> RabbitMqConfig.shortString(name, "header name", false));
        if (headers.containsKey(RabbitMqPublisher.PUBLISH_TOKEN)) {
            throw new IllegalArgumentException("Reserved RabbitMQ header " + RabbitMqPublisher.PUBLISH_TOKEN);
        }
    }

    /**
     * Encodes a JSON object as a persistent outgoing message with media type
     * {@code application/json} .
     *
     * @param body the JSON object to encode as UTF-8
     * @param messageId the identifier attached to the message, when supplied
     * @return the message to publish
     */
    public static RabbitMqMessage json(String messageId, JsonObject body) {
        return new RabbitMqMessage(messageId, body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", Map.of());
    }

    /**
     * {@return a copy of the outgoing body bytes}
     */
    @Override
    public byte[] body() {
        return body.clone();
    }
}
