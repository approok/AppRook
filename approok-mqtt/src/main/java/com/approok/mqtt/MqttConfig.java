package com.approok.mqtt;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

import com.approok.core.json.JsonObject;
import com.hivemq.client.mqtt.datatypes.MqttClientIdentifier;
import com.hivemq.client.mqtt.datatypes.MqttTopic;
import com.hivemq.client.mqtt.datatypes.MqttTopicFilter;

/**
 * Describes one MQTT client, broker endpoint, and set of named routes. Use {@link #of(JsonObject)}
 * to load the application settings, or construct it directly when configuring a client in Java.
 *
 *
 * @param protocolVersion the MQTT protocol version used for the connection
 * @param host the hostname or IP address
 * @param port the TCP port
 * @param clientId the client identifier
 * @param keepAliveSeconds the keep-alive interval in seconds
 * @param connectTimeoutMillis the connection timeout in milliseconds
 * @param publishTimeoutMillis the publish timeout in milliseconds
 * @param shutdownTimeoutMillis the shutdown timeout in milliseconds
 * @param session the MQTT session settings
 * @param limits the settings that bound the work admitted by the client or broker
 * @param credentials the optional username and password, or {@code null} for anonymous access
 * @param tls the TLS settings or flag for the connection
 * @param publishers the configured publishers, keyed by alias
 * @param subscriptions the configured subscriptions, keyed by alias
 */
public record MqttConfig(Protocol protocolVersion, String host, int port, String clientId,
        int keepAliveSeconds, int connectTimeoutMillis, int publishTimeoutMillis,
        int shutdownTimeoutMillis, Session session, Limits limits, Credentials credentials,
        Tls tls, Map<String, Publisher> publishers, Map<String, Subscription> subscriptions) {

    /**
     * Checks the endpoint and session settings, then copies the named routes. Each subscription
     * must use a distinct filter.
     *
     * @param protocolVersion the MQTT protocol version used for the connection
     * @param host the hostname or IP address
     * @param port the TCP port
     * @param clientId the client identifier
     * @param keepAliveSeconds the keep-alive interval in seconds
     * @param connectTimeoutMillis the connection timeout in milliseconds
     * @param publishTimeoutMillis the publish timeout in milliseconds
     * @param shutdownTimeoutMillis the shutdown timeout in milliseconds
     * @param session the MQTT session settings
     * @param limits the settings that bound the work admitted by the client or broker
     * @param credentials the optional username and password, or {@code null} for anonymous access
     * @param tls the TLS settings or flag for the connection
     * @param publishers the configured publishers, keyed by alias
     * @param subscriptions the configured subscriptions, keyed by alias
     * @throws IllegalArgumentException if a setting is invalid or does not match the selected MQTT
     *     version
     */
    public MqttConfig {
        Objects.requireNonNull(protocolVersion, "protocolVersion");
        requireText(host, "host");
        range(port, 1, 65535, "port");
        requireText(clientId, "clientId");
        MqttClientIdentifier.of(clientId);
        range(keepAliveSeconds, 1, 65535, "keepAliveSeconds");
        range(connectTimeoutMillis, 1, Integer.MAX_VALUE, "connectTimeoutMillis");
        range(publishTimeoutMillis, 1, Integer.MAX_VALUE, "publishTimeoutMillis");
        range(shutdownTimeoutMillis, 1, Integer.MAX_VALUE, "shutdownTimeoutMillis");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(limits, "limits");
        Objects.requireNonNull(tls, "tls");
        if (protocolVersion == Protocol.MQTT_3_1_1 && session.expirySeconds() != 0) {
            throw new IllegalArgumentException("MQTT 3.1.1 uses cleanSession instead of sessionExpirySeconds");
        }
        publishers = Map.copyOf(publishers);
        subscriptions = Map.copyOf(subscriptions);
        publishers.keySet().forEach(alias -> requireText(alias, "publisher alias"));
        Set<String> filters = new HashSet<>();
        subscriptions.forEach((alias, subscription) -> {
            requireText(alias, "subscription alias");
            if (!filters.add(subscription.topicFilter())) {
                throw new IllegalArgumentException("Each subscription must have a distinct topic filter");
            }
        });
    }

    /**
     * Reads the application's mqtt object.
     *
     * @param json the JSON object to read
     * @return the MQTT client settings
     */
    public static MqttConfig of(JsonObject json) {
        Objects.requireNonNull(json, "mqtt");
        Protocol protocol = switch (string(json, "protocolVersion", "5")) {
            case "3.1.1" -> Protocol.MQTT_3_1_1;
            case "5" -> Protocol.MQTT_5;
            default -> throw new IllegalArgumentException("protocolVersion must be 3.1.1 or 5");
        };
        JsonObject session = object(json, "session");
        boolean v5 = protocol == Protocol.MQTT_5;
        if (v5 ? session.containsKey("cleanSession")
                : session.containsKey("cleanStart") || session.containsKey("sessionExpirySeconds")) {
            throw new IllegalArgumentException("Session options do not match protocolVersion");
        }
        JsonObject limits = object(json, "limits");
        JsonObject tls = object(json, "tls");
        boolean tlsEnabled = bool(tls, "enabled", false);
        String username = string(json, "username", null);
        String password = string(json, "password", null);
        if (username == null && password != null) {
            throw new IllegalArgumentException("MQTT password requires a username");
        }
        String ca = string(tls, "caCertificate", null);
        return new MqttConfig(protocol, string(json, "host", null), integer(json, "port", tlsEnabled ? 8883 : 1883),
                string(json, "clientId", null), integer(json, "keepAliveSeconds", 30),
                integer(json, "connectTimeoutMillis", 5000), integer(json, "publishTimeoutMillis", 5000),
                integer(json, "shutdownTimeoutMillis", 5000),
                new Session(bool(session, v5 ? "cleanStart" : "cleanSession", true),
                        number(session, "sessionExpirySeconds", 0)),
                new Limits(integer(limits, "maxPendingPublishes", 128), integer(limits, "maxPendingDeliveries", 64)),
                username == null ? null : new Credentials(username, password),
                new Tls(tlsEnabled, ca == null ? null : Path.of(ca)),
                routes(json, "publishers", item -> new Publisher(string(item, "topic", null),
                        integer(item, "qos", 1), bool(item, "retain", false))),
                routes(json, "subscriptions", item -> new Subscription(string(item, "topicFilter", null),
                        integer(item, "qos", 1))));
    }

    /**
     * Chooses the wire protocol and session settings the client uses.
     */
    public enum Protocol {
        /**
         * MQTT 3.1.1 with its Clean Session flag.
         */
        MQTT_3_1_1,
        /**
         * MQTT 5 with Clean Start and session expiry.
         */
        MQTT_5
    }

    /**
     * clean is Clean Session in 3.1.1 and Clean Start in 5.
     *
     * @param clean whether the client requests a clean session
     * @param expirySeconds the session expiry interval in seconds
     */
    public record Session(boolean clean, long expirySeconds) {
        /**
         * Checks the expiry against the unsigned MQTT session expiry range.
         *
         * @param clean whether the client requests a clean session
         * @param expirySeconds the session expiry interval in seconds
         * @throws IllegalArgumentException if expiry is less than zero or exceeds the protocol
         *     maximum
         */
        public Session {
            range(expirySeconds, 0, 0xffff_ffffL, "sessionExpirySeconds");
        }
    }

    /**
     * Bounds outstanding publishes and deliveries so an overloaded client can reject or drop work.
     *
     * @param maxPendingPublishes the maximum number of outstanding publishes
     * @param maxPendingDeliveries the maximum number of pending deliveries
     */
    public record Limits(int maxPendingPublishes, int maxPendingDeliveries) {
        /**
         * Sets the positive capacity for each kind of pending operation.
         *
         * @param maxPendingPublishes the maximum number of outstanding publishes
         * @param maxPendingDeliveries the maximum number of pending deliveries
         * @throws IllegalArgumentException if either capacity is outside 1 to 65535
         */
        public Limits {
            range(maxPendingPublishes, 1, 65535, "maxPendingPublishes");
            range(maxPendingDeliveries, 1, 65535, "maxPendingDeliveries");
        }
    }

    /**
     * Supplies optional broker authentication for a client. Its string representation omits both
     * credentials.
     *
     * @param username the username used to authenticate
     * @param password the optional password for this username
     */
    public record Credentials(String username, String password) {
        /**
         * Sets the credentials to send when opening the connection.
         *
         * @param username the username used to authenticate
         * @param password the optional password for this username
         * @throws IllegalArgumentException if the username is missing or blank
         */
        public Credentials {
            requireText(username, "username");
        }

        @Override
        public String toString() {
            return "Credentials[redacted]";
        }
    }

    /**
     * A null CA selects the JVM trust store. Hostname verification is always enabled.
     *
     * @param enabled whether TLS is enabled for the connection
     * @param caCertificate the path to the CA certificate file, when configured
     */
    public record Tls(boolean enabled, Path caCertificate) {
        /**
         * Selects plain or TLS transport and optionally supplies a custom CA certificate.
         *
         * @param enabled whether TLS is enabled for the connection
         * @param caCertificate the path to the CA certificate file, when configured
         * @throws IllegalArgumentException if a custom CA is configured for plain transport
         */
        public Tls {
            if (!enabled && caCertificate != null) {
                throw new IllegalArgumentException("tls.caCertificate requires tls.enabled");
            }
        }
    }

    /**
     * Defines where a named publisher sends messages and how they are delivered.
     *
     * @param topic the exact topic to publish to
     * @param qos the MQTT quality-of-service level
     * @param retain whether the broker should retain the publication
     */
    public record Publisher(String topic, int qos, boolean retain) {
        /**
         * Checks the exact topic name and its requested delivery quality.
         *
         * @param topic the exact topic to publish to
         * @param qos the MQTT quality-of-service level
         * @param retain whether the broker should retain the publication
         * @throws IllegalArgumentException if the topic is invalid or QoS is outside 0 to 1
         */
        public Publisher {
            requireText(topic, "topic");
            MqttTopic.of(topic);
            range(qos, 0, 1, "qos");
        }
    }

    /**
     * Defines the messages a named subscription receives by topic filter.
     *
     * @param topicFilter the non-shared topic filter to subscribe to
     * @param qos the MQTT quality-of-service level
     */
    public record Subscription(String topicFilter, int qos) {
        /**
         * Checks the filter and requested QoS for a subscription.
         *
         * @param topicFilter the non-shared topic filter to subscribe to
         * @param qos the MQTT quality-of-service level
         * @throws IllegalArgumentException if the filter is invalid, is shared, or QoS is outside
         *     0 to 1
         */
        public Subscription {
            requireText(topicFilter, "topicFilter");
            if (MqttTopicFilter.of(topicFilter).isShared()) {
                throw new IllegalArgumentException("Shared subscriptions are outside the MQTT client API");
            }
            range(qos, 0, 1, "qos");
        }
    }

    private static <T> Map<String, T> routes(JsonObject json, String key, Function<JsonObject, T> parser) {
        JsonObject section = object(json, key);
        Map<String, T> result = new LinkedHashMap<>();
        for (String alias : section.fieldNames()) {
            JsonObject route = object(section, alias);
            result.put(alias, parser.apply(route));
        }
        return result;
    }

    private static JsonObject object(JsonObject json, String key) {
        if (!json.containsKey(key)) {
            return new JsonObject();
        }
        if (json.getValue(key) instanceof JsonObject || json.getValue(key) instanceof Map<?, ?>) {
            return json.getJsonObject(key);
        }
        throw new IllegalArgumentException(key + " must be a JSON object");
    }

    private static String string(JsonObject json, String key, String fallback) {
        return value(json, key, String.class, fallback);
    }

    private static boolean bool(JsonObject json, String key, boolean fallback) {
        return value(json, key, Boolean.class, fallback);
    }

    private static int integer(JsonObject json, String key, int fallback) {
        long value = number(json, key, fallback);
        range(value, Integer.MIN_VALUE, Integer.MAX_VALUE, key);
        return (int) value;
    }

    private static long number(JsonObject json, String key, long fallback) {
        Number value = value(json, key, Number.class, fallback);
        try {
            return new BigDecimal(value.toString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException error) {
            throw new IllegalArgumentException(key + " must be an integer");
        }
    }

    private static <T> T value(JsonObject json, String key, Class<T> type, T fallback) {
        if (!json.containsKey(key)) {
            return fallback;
        }
        Object value = json.getValue(key);
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException(key + " must be a " + type.getSimpleName());
        }
        return type.cast(value);
    }

    private static void requireText(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " must be provided");
        }
    }

    private static void range(long value, long min, long max, String key) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(key + " must be between " + min + " and " + max);
        }
    }
}
