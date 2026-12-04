package com.approok.mqtt;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

import com.approok.core.json.JsonObject;

/**
 * Holds the bytes sent or received on an MQTT topic. Use {@link #bytes(byte[])}
 * for binary data or {@link #json(JsonObject)} for a UTF-8 JSON object.
 *
 * {@snippet :
 * import com.approok.core.json.JsonObject;
 * import com.approok.mqtt.MqttMessage;
 *
 * MqttMessage message = MqttMessage.json(new JsonObject().put("status", "ready"));
 * byte[] payload = message.payload();
 * }
 */
public final class MqttMessage {
    private final byte[] payload;

    private MqttMessage(byte[] payload) {
        this.payload = payload;
    }

    /**
     * Builds an immutable message from binary payload bytes.
     *
     * @param payload the non-null payload bytes to copy
     * @return a message that owns its copy of the payload
     */
    public static MqttMessage bytes(byte[] payload) {
        return new MqttMessage(Objects.requireNonNull(payload, "payload").clone());
    }

    /**
     * Encodes a JSON object as a UTF-8 payload.
     *
     * @param payload the non-null object to encode as UTF-8 JSON
     * @return the immutable message to publish
     */
    public static MqttMessage json(JsonObject payload) {
        return new MqttMessage(Objects.requireNonNull(payload, "payload").encode().getBytes(StandardCharsets.UTF_8));
    }

    /**
     * {@return a copy of the message payload}
     */
    public byte[] payload() {
        return payload.clone();
    }

    /**
     * Decodes the payload as UTF-8 JSON.
     *
     * @return a new object parsed from the payload
     */
    public JsonObject json() {
        return new JsonObject(new String(payload, StandardCharsets.UTF_8));
    }
}
