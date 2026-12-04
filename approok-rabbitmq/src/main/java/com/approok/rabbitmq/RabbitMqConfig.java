package com.approok.rabbitmq;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import com.approok.core.json.JsonObject;

/** One named set of AMQP 0-9-1 publishers and subscriptions on a RabbitMQ connection. */
public final class RabbitMqConfig {
    /**
     * RabbitMQ routing for a logical publisher. An empty exchange selects the default exchange.
     *
     * @param exchange the target exchange, or an empty string for the default exchange
     * @param routingKey the routing key for the message
     */
    public record Publisher(String exchange, String routingKey) {
        /**
         * Checks the exchange and routing key against the AMQP short string limits.
         *
         * @param exchange the target exchange, or an empty string for the default exchange
         * @param routingKey the routing key for the message
         * @throws IllegalArgumentException if either routing value is invalid
         */
        public Publisher {
            shortString(exchange, "exchange", true);
            shortString(routingKey, "routingKey", true);
        }
    }

    /**
     * Queue and bounds for one consumer. Prefetch includes work currently in progress.
     *
     * @param queue the broker queue name
     * @param prefetch the number of deliveries RabbitMQ can send before acknowledgement
     * @param concurrency the number of concurrent delivery handlers
     */
    public record Subscription(String queue, int prefetch, int concurrency) {
        /**
         * Checks the queue name and requires concurrency to stay within the prefetch bound.
         *
         * @param queue the broker queue name
         * @param prefetch the number of deliveries RabbitMQ can send before acknowledgement
         * @param concurrency the number of concurrent delivery handlers
         * @throws IllegalArgumentException if the queue or limits are invalid
         */
        public Subscription {
            shortString(queue, "queue", false);
            range(prefetch, "prefetch", 1, 65535);
            range(concurrency, "concurrency", 1, prefetch);
        }
    }

    final String host;
    final int port;
    final String virtualHost;
    final String username;
    private final String password;
    final boolean tls;
    final Path caFile;
    final int connectTimeoutMillis;
    final int publishTimeoutMillis;
    final int shutdownTimeoutMillis;
    final int maxPendingConfirms;
    final int recoveryIntervalMillis;
    final Map<String, Publisher> publishers;
    final Map<String, Subscription> subscriptions;

    private RabbitMqConfig(Builder builder) {
        host = required(builder.host, "host");
        tls = builder.tls;
        caFile = builder.caFile;
        if (!tls && caFile != null) {
            throw new IllegalArgumentException("tls.caFile requires tls.enabled");
        }
        port = builder.port == null ? (tls ? 5671 : 5672) : range(builder.port, "port", 1, 65535);
        virtualHost = shortString(builder.virtualHost, "virtualHost", false);
        username = shortString(builder.username, "username", false);
        password = required(builder.password, "password");
        connectTimeoutMillis = range(builder.connectTimeoutMillis, "connectTimeoutMillis", 1, Integer.MAX_VALUE);
        publishTimeoutMillis = range(builder.publishTimeoutMillis, "publishTimeoutMillis", 1, Integer.MAX_VALUE);
        shutdownTimeoutMillis = range(builder.shutdownTimeoutMillis, "shutdownTimeoutMillis", 1, Integer.MAX_VALUE);
        maxPendingConfirms = range(builder.maxPendingConfirms, "maxPendingConfirms", 1, Integer.MAX_VALUE);
        recoveryIntervalMillis = range(builder.recoveryIntervalMillis, "recoveryIntervalMillis", 1, Integer.MAX_VALUE);
        publishers = Map.copyOf(builder.publishers);
        subscriptions = Map.copyOf(builder.subscriptions);
    }

    /**
     * Reads an expanded application.rabbitmq section. A missing credential fails validation.
     *
     * @param json the JSON object to read
     * @return the parsed RabbitMQ settings
     */
    public static RabbitMqConfig of(JsonObject json) {
        Objects.requireNonNull(json, "application.rabbitmq");
        Builder builder = builder()
                .host(string(json, "host", null))
                .virtualHost(string(json, "virtualHost", "/"))
                .credentials(string(json, "username", null), string(json, "password", null))
                .connectTimeoutMillis(integer(json, "connectTimeoutMillis", 5000))
                .publishTimeoutMillis(integer(json, "publishTimeoutMillis", 5000))
                .shutdownTimeoutMillis(integer(json, "shutdownTimeoutMillis", 5000))
                .maxPendingConfirms(integer(json, "maxPendingConfirms", 128))
                .recoveryIntervalMillis(integer(json, "recoveryIntervalMillis", 5000));
        if (json.containsKey("port")) {
            builder.port(integer(json, "port", 0));
        }
        if (json.containsKey("tls")) {
            JsonObject tls = object(json, "tls");
            Object enabled = tls.getValue("enabled");
            if (tls.containsKey("enabled") && !(enabled instanceof Boolean)) {
                throw new IllegalArgumentException("tls.enabled must be a boolean");
            }
            builder.tls(Boolean.TRUE.equals(enabled));
            if (tls.containsKey("caFile")) {
                builder.caFile(Path.of(required(string(tls, "caFile", null), "tls.caFile")));
            }
        }
        if (json.containsKey("publishers")) {
            JsonObject publishers = object(json, "publishers");
            for (String name : publishers.fieldNames()) {
                JsonObject destination = object(publishers, name);
                builder.publisher(name, string(destination, "exchange", null), string(destination, "routingKey", null));
            }
        }
        if (json.containsKey("subscriptions")) {
            JsonObject subscriptions = object(json, "subscriptions");
            for (String name : subscriptions.fieldNames()) {
                JsonObject subscription = object(subscriptions, name);
                builder.subscription(name, string(subscription, "queue", null),
                        integer(subscription, "prefetch", 16), integer(subscription, "concurrency", 1));
            }
        }
        return builder.build();
    }

    /**
     * Creates a programmatic configuration with the same defaults and validation as JSON.
     *
     * @return a builder with defaults for optional settings
     */
    public static Builder builder() {
        return new Builder();
    }

    String password() {
        return password;
    }

    static JsonObject object(JsonObject parent, String key) {
        Object value = parent.getValue(key);
        if (!(value instanceof Map<?, ?> || value instanceof JsonObject)) {
            throw new IllegalArgumentException(key + " must be a JSON object");
        }
        return parent.getJsonObject(key);
    }

    static String string(JsonObject json, String key, String fallback) {
        if (!json.containsKey(key)) {
            return fallback;
        }
        Object value = json.getValue(key);
        if (value == null || value instanceof String) {
            return (String) value;
        }
        throw new IllegalArgumentException(key + " must be a string");
    }

    private static int integer(JsonObject json, String key, int fallback) {
        if (!json.containsKey(key)) {
            return fallback;
        }
        Object value = json.getValue(key);
        if (value instanceof Integer integer) {
            return integer;
        }
        if (value instanceof Long number && number >= Integer.MIN_VALUE && number <= Integer.MAX_VALUE) {
            return number.intValue();
        }
        throw new IllegalArgumentException(key + " must be an integer");
    }

    static String shortString(String value, String name, boolean emptyAllowed) {
        if (value == null || (!emptyAllowed && value.isBlank())
                || value.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 255) {
            throw new IllegalArgumentException(name + " must be a valid AMQP short string");
        }
        return value;
    }

    static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " is required");
        }
        return value;
    }

    private static int range(int value, String name, int min, int max) {
        if (value < min || value > max) {
            throw new IllegalArgumentException(name + " must be between " + min + " and " + max);
        }
        return value;
    }

    /** Programmatic counterpart of the RabbitMQ JSON configuration. */
    public static final class Builder {
        private String host;
        private Integer port;
        private String virtualHost = "/";
        private String username;
        private String password;
        private boolean tls;
        private Path caFile;
        private int connectTimeoutMillis = 5000;
        private int publishTimeoutMillis = 5000;
        private int shutdownTimeoutMillis = 5000;
        private int maxPendingConfirms = 128;
        private int recoveryIntervalMillis = 5000;
        private final Map<String, Publisher> publishers = new LinkedHashMap<>();
        private final Map<String, Subscription> subscriptions = new LinkedHashMap<>();

        private Builder() {}

        /**
         * Chooses the broker host.
         *
         * @param value the hostname or IP address
         * @return this builder
         */
        public Builder host(String value) {
            host = value;
            return this;
        }

        /**
         * Overrides the AMQP port.
         *
         * @param value the broker port from 1 to 65535
         * @return this builder
         */
        public Builder port(int value) {
            port = value;
            return this;
        }

        /**
         * Selects the broker's virtual host.
         *
         * @param value the AMQP virtual host name
         * @return this builder
         */
        public Builder virtualHost(String value) {
            virtualHost = value;
            return this;
        }

        /**
         * Sets the credentials for the AMQP connection.
         *
         * @param user the broker username
         * @param secret the broker password
         * @return this builder
         */
        public Builder credentials(String user, String secret) {
            username = user;
            password = secret;
            return this;
        }

        /**
         * Chooses whether the connection uses TLS.
         *
         * @param enabled whether to connect over TLS
         * @return this builder
         */
        public Builder tls(boolean enabled) {
            tls = enabled;
            return this;
        }

        /**
         * Uses this PEM CA bundle. When omitted, TLS uses the JVM trust store.
         *
         * @param value the CA certificate file, or {@code null} to use the JVM trust store
         * @return this builder
         */
        public Builder caFile(Path value) {
            caFile = value;
            return this;
        }

        /**
         * Bounds the time allowed to establish a connection.
         *
         * @param value the positive timeout in milliseconds
         * @return this builder
         */
        public Builder connectTimeoutMillis(int value) {
            connectTimeoutMillis = value;
            return this;
        }

        /**
         * Bounds how long a publish waits for its outcome.
         *
         * @param value the positive timeout in milliseconds
         * @return this builder
         */
        public Builder publishTimeoutMillis(int value) {
            publishTimeoutMillis = value;
            return this;
        }

        /**
         * Bounds how long close waits for pending work.
         *
         * @param value the positive timeout in milliseconds
         * @return this builder
         */
        public Builder shutdownTimeoutMillis(int value) {
            shutdownTimeoutMillis = value;
            return this;
        }

        /**
         * Limits publishes that can wait for a broker confirmation at once.
         *
         * @param value the positive pending confirmation limit
         * @return this builder
         */
        public Builder maxPendingConfirms(int value) {
            maxPendingConfirms = value;
            return this;
        }

        /**
         * Sets the delay between broker recovery attempts.
         *
         * @param value the positive interval in milliseconds
         * @return this builder
         */
        public Builder recoveryIntervalMillis(int value) {
            recoveryIntervalMillis = value;
            return this;
        }

        /**
         * Adds routing for a publisher used by name.
         *
         * @param name the publisher name that callers pass to publish
         * @param exchange the broker exchange name
         * @param routingKey the routing key for the message
         * @return this builder
         */
        public Builder publisher(String name, String exchange, String routingKey) {
            publishers.put(required(name, "publisher name"), new Publisher(exchange, routingKey));
            return this;
        }

        /**
         * Adds a named consumer route and limits the deliveries it admits.
         *
         * @param name the subscription name passed when subscribing
         * @param queue the broker queue name
         * @param prefetch the number of deliveries RabbitMQ can send before acknowledgement
         * @param concurrency the number of concurrent delivery handlers
         * @return this builder
         */
        public Builder subscription(String name, String queue, int prefetch, int concurrency) {
            subscriptions.put(required(name, "subscription name"), new Subscription(queue, prefetch, concurrency));
            return this;
        }

        /**
         * Validates the builder settings and freezes the route maps.
         *
         * @return the configuration for one broker connection
         * @throws IllegalArgumentException if a required setting or limit is invalid
         */
        public RabbitMqConfig build() {
            return new RabbitMqConfig(this);
        }
    }
}
