package com.approok.mqtt.broker;

import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import javax.net.ssl.KeyManagerFactory;

import com.approok.core.json.JsonObject;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectReader;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslProvider;

/**
 * Configuration for the single-node MQTT broker, including its listeners, session store, and admission limits.
 *
 * @param protocols the MQTT protocol versions accepted by the broker
 * @param listeners the configured listeners
 * @param store the broker's session store settings
 * @param limits the settings that bound the work admitted by the client or broker
 */
public record MqttBrokerConfig(List<String> protocols, List<Listener> listeners, Store store, Limits limits) {
    private static final ObjectReader READER = JsonMapper.builder()
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .build().readerFor(MqttBrokerConfig.class);

    /**
     * Fills in omitted settings, copies the listener list, and checks the supported protocol profile.
     *
     * @param protocols the MQTT protocol versions accepted by the broker
     * @param listeners the configured listeners
     * @param store the broker's session store settings
     * @param limits the settings that bound the work admitted by the client or broker
     * @throws IllegalArgumentException if the protocol is unsupported or the supplied listener
     *     list is empty
     */
    public MqttBrokerConfig {
        protocols = protocols == null ? List.of("3.1.1") : List.copyOf(protocols);
        if (!protocols.equals(List.of("3.1.1"))
                && !(protocols.size() == 2 && protocols.containsAll(List.of("3.1.1", "5")))) {
            throw new IllegalArgumentException("Supported protocol profiles: [3.1.1] or [3.1.1, 5]");
        }
        listeners = listeners == null ? List.of(new Listener("127.0.0.1", 1883, false, null)) : List.copyOf(listeners);
        if (listeners.isEmpty()) throw new IllegalArgumentException("At least one MQTT listener is required");
        store = store == null ? new Store("memory") : store;
        limits = limits == null ? new Limits(null, null, null) : limits;
    }

    /**
     * {@return the default loopback listener, in-memory store, and broker limits}
     */
    public static MqttBrokerConfig defaults() {
        return new MqttBrokerConfig(null, null, null, null);
    }

    /**
     * Reads the broker settings from an application configuration.
     *
     * @param settings the settings used to produce this report
     * @return the parsed broker settings
     * @throws IllegalArgumentException if the configuration cannot be read or validated
     */
    public static MqttBrokerConfig of(JsonObject settings) {
        try {
            return READER.readValue(Objects.requireNonNull(settings, "mqttBrokerConfig").encode());
        } catch (JsonProcessingException invalid) {
            // Parser messages may contain a value from the TLS credentials.
            throw new IllegalArgumentException("Invalid mqttBrokerConfig at " +
                    (invalid instanceof com.fasterxml.jackson.databind.JsonMappingException e ? e.getPathReference() : "root"));
        }
    }

    /**
     * Port zero asks the OS to select a port. Remote anonymous access requires explicit opt-in.
     *
     * @param host the hostname or IP address
     * @param port the listener port, zero to let the OS choose, or {@code null} for the default
     * @param allowRemoteAnonymous whether anonymous clients may connect from a remote address
     * @param tls the server TLS key store settings, or {@code null} for plain TCP
     */
    public record Listener(String host, Integer port, boolean allowRemoteAnonymous, Tls tls) {
        /**
         * Applies loopback and port defaults and validates the listener address.
         *
         * @param host the bind address, or {@code null} for loopback
         * @param port the listener port, zero to let the OS choose, or {@code null} for the
         *     default
         * @param allowRemoteAnonymous whether anonymous clients may connect from a remote address
         * @param tls the server TLS key store settings, or {@code null} for plain TCP
         * @throws IllegalArgumentException if the address is blank or the port is out of range
         */
        public Listener {
            host = host == null ? "127.0.0.1" : host;
            port = port == null ? (tls == null ? 1883 : 8883) : port;
            if (host.isBlank() || port < 0 || port > 65535) throw new IllegalArgumentException("Invalid listener address");
        }
    }

    /**
     * Selects an in-memory or journal-backed session store. The journal requires the optional
     * SQLite JDBC driver and exclusive access to its directory.
     *
     * @param type {@code memory} or {@code journal}
     * @param directory the local journal directory, required only for the journal store
     * @param stopTimeoutMillis the positive journal shutdown timeout in milliseconds, or {@code null} for the default
     */
    public record Store(String type, String directory, Integer stopTimeoutMillis) {
        /**
         * Selects an in-memory store without a journal directory.
         * @param type the store name, {@code memory}
         * @throws IllegalArgumentException if the type is unsupported or requires a directory
         */
        public Store(String type) { this(type, null, null); }
        /**
         * Selects a store with the default journal shutdown timeout.
         * @param type {@code memory} or {@code journal}
         * @param directory the local directory for a journal, or {@code null} for memory
         */
        public Store(String type, String directory) { this(type, directory, null); }

        /** Validates the store options and applies the default journal shutdown timeout. */
        public Store {
            if ("journal".equals(type)) {
                if (directory == null || directory.isBlank()) throw new IllegalArgumentException("Journal directory is required");
                stopTimeoutMillis = stopTimeoutMillis == null ? 5000 : stopTimeoutMillis;
                if (stopTimeoutMillis < 1) throw new IllegalArgumentException("Journal stop timeout must be positive");
            } else if (!"memory".equals(type) || directory != null || stopTimeoutMillis != null) {
                throw new IllegalArgumentException("Expected memory store or journal store with a directory");
            }
        }
    }

    /**
     * Pending fan-out is charged once per publication and by wire bytes times remaining recipients.
     * In journal mode the same two limits independently bound packets awaiting the store worker.
     * If either limit is exhausted, the incoming QoS 0 publication is dropped before any delivery.
     * An individual recipient whose channel is unwritable can also miss a QoS 0 delivery.
     * Pending QoS 1 deliveries, including offline first deliveries, share the same per-session
     * message limit and broker-wide wire-byte budget until PUBACK or session discard.
     * Persistent subscriptions are charged 256 bytes per binding plus two bytes per UTF-16
     * code unit in the topic, including while offline. Exceeding the budget fails that SUBACK entry.
     * The persistent session count is bounded separately. A publisher whose QoS 1 work cannot be
     * accepted is disconnected without PUBACK. A subscriber PUBACK or a clean start frees credit.
     *
     * @param maxConnections the maximum number of client connections
     * @param maxPacketBytes the maximum MQTT packet size in bytes
     * @param maxSubscriptionsPerSession the subscription limit per client session
     * @param maxPendingFanoutJobs the maximum number of queued fan-out jobs
     * @param maxPendingFanoutBytes the byte limit for queued fan-out work
     * @param maxPersistentSessions the maximum number of persistent sessions
     * @param maxInflightPerSession the number of QoS 1 deliveries that can await acknowledgement per session
     * @param maxInflightBytesTotal the broker-wide wire-byte budget for unacknowledged QoS 1 deliveries
     * @param maxPersistentSubscriptionBytesTotal the byte budget for persistent subscription bindings
     */
    public record Limits(Integer maxConnections, Integer maxPacketBytes, Integer maxSubscriptionsPerSession,
                         Integer maxPendingFanoutJobs, Long maxPendingFanoutBytes, Integer maxPersistentSessions,
                         Integer maxInflightPerSession, Long maxInflightBytesTotal,
                         Long maxPersistentSubscriptionBytesTotal) {
        /**
         * Sets connection, packet, subscription and fan-out limits, using defaults for persistent state.
         * @param maxConnections maximum client connections
         * @param maxPacketBytes maximum wire size of a packet in bytes
         * @param maxSubscriptionsPerSession maximum subscriptions in one session
         * @param maxPendingFanoutJobs maximum number of queued fan-out jobs
         * @param maxPendingFanoutBytes wire-byte budget for queued fan-out work
         */
        public Limits(Integer maxConnections, Integer maxPacketBytes, Integer maxSubscriptionsPerSession,
                      Integer maxPendingFanoutJobs, Long maxPendingFanoutBytes) {
            this(maxConnections, maxPacketBytes, maxSubscriptionsPerSession, maxPendingFanoutJobs,
                    maxPendingFanoutBytes, null, null, null, null);
        }

        /**
         * Sets connection, packet size, and subscription limits while using defaults for pending
         * fan-out work.
         *
         * @param maxConnections the maximum number of client connections
         * @param maxPacketBytes the maximum MQTT packet size in bytes
         * @param maxSubscriptionsPerSession the subscription limit per client session
         */
        public Limits(Integer maxConnections, Integer maxPacketBytes, Integer maxSubscriptionsPerSession) {
            this(maxConnections, maxPacketBytes, maxSubscriptionsPerSession, null, null);
        }

        /**
         * Sets the broker admission limits, using the defaults for omitted limits.
         *
         * @param maxConnections the maximum number of client connections
         * @param maxPacketBytes the maximum MQTT packet size in bytes
         * @param maxSubscriptionsPerSession the subscription limit per client session
         * @param maxPendingFanoutJobs the maximum number of queued fan-out jobs
         * @param maxPendingFanoutBytes the byte limit for queued fan-out work
         * @param maxPersistentSessions the maximum number of persistent sessions
         * @param maxInflightPerSession the number of QoS 1 deliveries that can await acknowledgement per session
         * @param maxInflightBytesTotal the broker-wide wire-byte budget for unacknowledged QoS 1 deliveries
         * @param maxPersistentSubscriptionBytesTotal the byte budget for persistent subscription bindings
         * @throws IllegalArgumentException if a count or byte limit is invalid
         */
        public Limits {
            maxConnections = maxConnections == null ? 1000 : maxConnections;
            maxPacketBytes = maxPacketBytes == null ? 262144 : maxPacketBytes;
            maxSubscriptionsPerSession = maxSubscriptionsPerSession == null ? 64 : maxSubscriptionsPerSession;
            maxPendingFanoutJobs = maxPendingFanoutJobs == null ? 1024 : maxPendingFanoutJobs;
            maxPendingFanoutBytes = maxPendingFanoutBytes == null ? 16L * 1024 * 1024 : maxPendingFanoutBytes;
            maxPersistentSessions = maxPersistentSessions == null ? maxConnections : maxPersistentSessions;
            maxInflightPerSession = maxInflightPerSession == null ? 32 : maxInflightPerSession;
            maxInflightBytesTotal = maxInflightBytesTotal == null ? 16L * 1024 * 1024 : maxInflightBytesTotal;
            maxPersistentSubscriptionBytesTotal = maxPersistentSubscriptionBytesTotal == null
                    ? 8L * 1024 * 1024 : maxPersistentSubscriptionBytesTotal;
            if (maxConnections < 1 || maxPacketBytes < 2 || maxPacketBytes > 268435460 || maxSubscriptionsPerSession < 1
                    || maxPendingFanoutJobs < 1 || maxPendingFanoutBytes < 1 || maxPersistentSessions < 1
                    || maxInflightPerSession < 1 || maxInflightPerSession > 65535 || maxInflightBytesTotal < 1
                    || maxPersistentSubscriptionBytesTotal < 1)
                throw new IllegalArgumentException("Invalid MQTT broker limits");
        }
    }

    /**
     * Identifies the key store used to secure a broker listener.
     *
     * @param keyStoreFilePath the path to the server key store
     * @param keyStoreType the key store format, or {@code null} to use {@code PKCS12}
     * @param keyStorePassword the password used to open the server key store
     */
    public record Tls(String keyStoreFilePath, String keyStoreType, String keyStorePassword) {
        /**
         * Selects the file and format used to load the server key.
         *
         * @param keyStoreFilePath the path to the server key store
         * @param keyStoreType the key store format, or {@code null} to use {@code PKCS12}
         * @param keyStorePassword the password used to open the server key store
         * @throws IllegalArgumentException if the key store format is unsupported
         */
        public Tls {
            Objects.requireNonNull(keyStoreFilePath, "keyStoreFilePath");
            Objects.requireNonNull(keyStorePassword, "keyStorePassword");
            keyStoreType = keyStoreType == null ? "PKCS12" : keyStoreType;
            if (!List.of("JKS", "PKCS12").contains(keyStoreType)) throw new IllegalArgumentException("Unsupported key store type");
        }

        SslContext serverContext() throws Exception {
            var keys = KeyStore.getInstance(keyStoreType);
            char[] password = keyStorePassword.toCharArray();
            try (var input = java.nio.file.Files.newInputStream(Path.of(keyStoreFilePath))) {
                keys.load(input, password);
                boolean hasKey = false;
                for (String alias : Collections.list(keys.aliases())) {
                    if (keys.entryInstanceOf(alias, KeyStore.PrivateKeyEntry.class)) hasKey = true;
                }
                if (!hasKey) throw new IllegalArgumentException("TLS key store has no private key");
                var factory = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
                factory.init(keys, password);
                return SslContextBuilder.forServer(factory).sslProvider(SslProvider.JDK)
                        .protocols("TLSv1.3", "TLSv1.2").build();
            } finally {
                java.util.Arrays.fill(password, '\0');
            }
        }

        @Override public String toString() { return "Tls[keyStoreType=" + keyStoreType + "]"; }
    }
}
