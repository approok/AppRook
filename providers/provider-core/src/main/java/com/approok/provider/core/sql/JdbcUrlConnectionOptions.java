package com.approok.provider.core.sql;

import java.util.Properties;

/** JDBC settings for adapters that accept a complete driver URL. */
public abstract class JdbcUrlConnectionOptions extends SQLConnectionOptions {
    private static final long serialVersionUID = 1L;
    private final String urlPrefix;

    protected JdbcUrlConnectionOptions(String urlPrefix, String url) {
        this.urlPrefix = urlPrefix;
        setConnectionURL(url);
    }

    @Override
    public final void buildURL() {
        if (getConnectionURL() == null || !getConnectionURL().startsWith(urlPrefix)
                || (databaseTarget().isEmpty() && !isConnectionScoped(""))) {
            throw new IllegalArgumentException("Supply a JDBC URL beginning with " + urlPrefix);
        }
    }

    void validatePoolSize(int size) {
        buildURL();
        if (size > 1 && isConnectionScoped(databaseTarget())) {
            throw new IllegalArgumentException(
                    "An unnamed in-memory database requires a pool size of one. Use a named database to share it.");
        }
    }

    /** Returns whether the driver gives each physical connection a private database for this target. */
    protected boolean isConnectionScoped(String target) {
        return false;
    }

    private String databaseTarget() {
        String url = getConnectionURL();
        int properties = url.indexOf(';', urlPrefix.length());
        return url.substring(urlPrefix.length(), properties < 0 ? url.length() : properties).strip();
    }

    /** Copies driver properties and applies the separately supplied credentials. */
    public final Properties driverProperties() {
        Properties properties = new Properties();
        Properties configured = getConfigurationProperties();
        if (configured != null) {
            for (String name : configured.stringPropertyNames()) {
                properties.setProperty(driverPropertyName(name), configured.getProperty(name));
            }
        }
        if (getUser() != null) properties.setProperty("user", getUser());
        if (getPassword() != null) properties.setProperty("password", getPassword());
        return properties;
    }

    /** Adapts a configured name before the explicit user and password are applied. */
    protected String driverPropertyName(String name) {
        return name;
    }
}
