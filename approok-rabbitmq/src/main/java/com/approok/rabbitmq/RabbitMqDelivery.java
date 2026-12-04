package com.approok.rabbitmq;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import com.approok.core.json.JsonObject;
import com.rabbitmq.client.Delivery;
import com.rabbitmq.client.LongString;

/** An incoming AMQP delivery. Messages from external publishers may have no message ID. */
public final class RabbitMqDelivery {
    private final Delivery delivery;
    private final Map<String, Object> headers;

    RabbitMqDelivery(Delivery delivery) {
        this.delivery = delivery;
        var properties = delivery.getProperties().getHeaders();
        var exposedHeaders = new LinkedHashMap<String, Object>();
        if (properties != null) {
            properties.forEach((name, value) -> {
                if (!RabbitMqPublisher.PUBLISH_TOKEN.equals(name)) {
                    exposedHeaders.put(name, value instanceof LongString text ? text.toString() : value);
                }
            });
        }
        headers = Collections.unmodifiableMap(exposedHeaders);
    }

    /**
     * {@return the sender's message identifier, or {@code null} if it was omitted}
     */
    public String messageId() {
        return delivery.getProperties().getMessageId();
    }

    /**
     * {@return the sender's media type, or {@code null} if it was omitted}
     */
    public String contentType() {
        return delivery.getProperties().getContentType();
    }

    /**
     * {@return the exchange through which the broker routed the delivery}
     */
    public String exchange() {
        return delivery.getEnvelope().getExchange();
    }

    /**
     * {@return the routing key on the delivery}
     */
    public String routingKey() {
        return delivery.getEnvelope().getRoutingKey();
    }

    /**
     * {@return the redelivery flag supplied by RabbitMQ}
     */
    public boolean redelivered() {
        return delivery.getEnvelope().isRedeliver();
    }

    /**
     * {@return the delivered headers as a read-only map with internal publish metadata removed}
     */
    public Map<String, Object> headers() {
        return headers;
    }

    /**
     * {@return a copy of the delivered bytes}
     */
    public byte[] body() {
        return delivery.getBody().clone();
    }

    /**
     * Decodes the body as a UTF-8 JSON object.
     *
     * @return a new object parsed from the body
     */
    public JsonObject bodyAsJson() {
        return new JsonObject(new String(delivery.getBody(), StandardCharsets.UTF_8));
    }
}
