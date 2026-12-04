package com.approok.provider.core.keyvalue;

import java.time.Duration;
import java.util.Objects;

/**
 * Configuration for a single key-value endpoint. The timeout applies to connection and commands.
 * A null username selects the server's default user. TLS uses server identity verification.
 *
 * @param host the hostname or IP address
 * @param port the TCP port
 * @param username the username used to authenticate
 * @param password the password used to authenticate
 * @param tls the TLS settings or flag for the connection
 * @param timeout the duration allowed for the operation
 */
public record KeyValueConnectionOptions(String host, int port, String username, String password,
                                        boolean tls, Duration timeout) {

    /**
     * Checks the server address, authentication settings, and timeout.
     *
     * @param timeout the timeout for both connecting and running commands, at least one
     *     millisecond
     * @param host the hostname or IP address
     * @param port the TCP port
     * @param username the username used to authenticate
     * @param password the password used to authenticate
     * @param tls the TLS settings or flag for the connection
     * @throws IllegalArgumentException if a connection setting is invalid
     */
    public KeyValueConnectionOptions {
        if (host == null || host.isBlank()) throw new IllegalArgumentException("Key-value host is required");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("Key-value port is out of range");
        if (username != null && (username.isBlank() || password == null)) {
            throw new IllegalArgumentException("A key-value username requires a password");
        }
        Objects.requireNonNull(timeout, "Key-value timeout is required");
        if (timeout.toMillis() <= 0) throw new IllegalArgumentException("Key-value timeout must be at least 1 ms");
    }

    @Override
    public String toString() {
        return "KeyValueConnectionOptions[host=" + host + ", port=" + port
                + ", tls=" + tls + ", timeout=" + timeout + "]";
    }
}
