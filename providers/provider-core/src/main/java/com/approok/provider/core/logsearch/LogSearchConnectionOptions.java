package com.approok.provider.core.logsearch;

import java.net.URI;
import java.util.Objects;
import java.util.regex.Pattern;

/** Log search settings for one Elasticsearch endpoint and one index. */
public final class LogSearchConnectionOptions {
    private static final Pattern INDEX_NAME = Pattern.compile("[a-z0-9][a-z0-9._-]{0,126}");
    private final URI endpoint;
    private final String index;
    private final String username;
    private final String password;

    /**
     * Targets one Elasticsearch index and makes requests without Basic authentication until
     * credentials are supplied.
     *
     * @param index the lowercase index name
     * @param endpoint the destination URI
     * @throws IllegalArgumentException if the endpoint or index is invalid
     */
    public LogSearchConnectionOptions(URI endpoint, String index) {
        this(endpoint, index, null, null);
    }

    /**
     * Targets one Elasticsearch index and makes requests without Basic authentication until
     * credentials are supplied.
     *
     * @param index the lowercase index name
     * @throws IllegalArgumentException if the endpoint or index is invalid
     */
    private LogSearchConnectionOptions(URI endpoint, String index, String username, String password) {
        Objects.requireNonNull(endpoint, "Log search endpoint is required");
        String path = endpoint.getRawPath();
        if (endpoint.getHost() == null || endpoint.getUserInfo() != null || endpoint.getRawQuery() != null
                || endpoint.getRawFragment() != null || !(path.isEmpty() || path.equals("/"))
                || !("http".equalsIgnoreCase(endpoint.getScheme()) || "https".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new IllegalArgumentException("Use an HTTP or HTTPS endpoint without a path, credentials, query or fragment");
        }
        if (index == null || !INDEX_NAME.matcher(index).matches()) {
            throw new IllegalArgumentException("Supply a lowercase Elasticsearch index name");
        }
        this.endpoint = endpoint;
        this.index = index;
        this.username = username;
        this.password = password;
    }

    /**
     * Returns a copy with Basic authentication, using HTTPS or a numeric loopback HTTP endpoint.
     *
     * @param username the username used to authenticate
     * @param password the password used to authenticate
     * @return a copy with the specified credentials
     */
    public LogSearchConnectionOptions withBasicAuth(String username, String password) {
        if (username == null || username.isBlank() || username.contains(":") || password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Supply a valid username and password");
        }
        String host = endpoint.getHost();
        if (!"https".equalsIgnoreCase(endpoint.getScheme())
                && !("127.0.0.1".equals(host) || "[::1]".equals(host))) {
            throw new IllegalArgumentException("Elasticsearch Basic authentication requires HTTPS or numeric loopback HTTP");
        }
        return new LogSearchConnectionOptions(endpoint, index, username, password);
    }

    /**
     * {@return the endpoint without credentials or an index path}
     */
    public URI endpoint() { return endpoint; }
    /**
     * {@return the index used to store and search logs}
     */
    public String index() { return index; }
    /**
     * {@return the Basic authentication username, or {@code null} when not configured}
     */
    public String username() { return username; }
    /**
     * {@return the Basic authentication password, or {@code null} when not configured}
     */
    public String password() { return password; }
}
