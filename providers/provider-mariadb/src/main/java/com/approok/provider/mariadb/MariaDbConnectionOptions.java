package com.approok.provider.mariadb;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Properties;

import com.approok.provider.core.sql.SQLConnectionOptions;

/** Configuration for a MariaDB Connector/J connection. Configure it before opening the pool. */
public class MariaDbConnectionOptions extends SQLConnectionOptions {
    private static final long serialVersionUID = 1L;
    private static final String JDBC_PREFIX = "jdbc:mariadb:";
    /**
     * The native MariaDB TCP port used until a different port is configured.
     */
    public static final int DEFAULT_PORT = 3306;
    /**
     * The native JDBC URL supplied directly by the caller, when set.
     */
    private String explicitUrl;

    /**
     * Starts with the standard MariaDB port. Set the host and database before opening a pool.
     */
    public MariaDbConnectionOptions() {
        super.setPort(DEFAULT_PORT);
    }

    @Override
    public MariaDbConnectionOptions setHost(String host) {
        super.setHost(host);
        return this;
    }

    @Override
    public MariaDbConnectionOptions setPort(int port) {
        super.setPort(port);
        return this;
    }

    @Override
    public MariaDbConnectionOptions setDatabase(String database) {
        super.setDatabase(database);
        return this;
    }

    @Override
    public MariaDbConnectionOptions setUser(String user) {
        super.setUser(user);
        return this;
    }

    @Override
    public MariaDbConnectionOptions setPassword(String password) {
        super.setPassword(password);
        return this;
    }

    /** Selects a native Connector/J URL. Pass null to use the typed settings again. */
    @Override
    public void setConnectionURL(String url) {
        explicitUrl = url;
        super.setConnectionURL(url);
    }

    @Override
    public void buildURL() {
        super.setConnectionURL(jdbcUrl());
    }

    String jdbcUrl() {
        if (explicitUrl != null) {
            if (!explicitUrl.startsWith(JDBC_PREFIX)) {
                throw new IllegalArgumentException("MariaDB requires a jdbc:mariadb: URL");
            }
            return explicitUrl;
        }

        var host = getHost();
        var database = getDatabase();
        int port = getPort();
        if (host == null || host.isBlank() || port < 1 || port > 65535) {
            throw new IllegalArgumentException("MariaDB requires a host and a valid port");
        }
        if (database == null || database.isBlank() || database.indexOf('/') >= 0 || database.indexOf('?') >= 0) {
            throw new IllegalArgumentException("MariaDB requires a database name without URL delimiters");
        }
        try {
            // The Connector/J parser reads the database segment as written, without URL decoding it.
            return "jdbc:" + new URI("mariadb", null, host, port, null, null, null) + "/" + database;
        } catch (URISyntaxException error) {
            throw new IllegalArgumentException("Invalid MariaDB host", error);
        }
    }

    Properties driverProperties() {
        var result = new Properties();
        var configured = getConfigurationProperties();
        if (configured != null) {
            for (String name : configured.stringPropertyNames()) {
                result.setProperty(name, configured.getProperty(name));
            }
        }
        if (getUser() != null) result.setProperty("user", getUser());
        if (getPassword() != null) result.setProperty("password", getPassword());
        return result;
    }
}
