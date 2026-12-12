package com.approok.provider.snowflake;

import java.net.URI;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.JdbcUrlConnectionOptions;

/** Snowflake JDBC endpoint and driver settings. Configure them before opening the pool. */
public final class SnowflakeConnectionOptions extends JdbcUrlConnectionOptions {
    private static final long serialVersionUID = 1L;
    private static final String PREFIX = "jdbc:snowflake:";
    private static final String AUTO_URL = PREFIX + "auto";

    /** Creates settings for a Snowflake endpoint or a Snowflake connections.toml profile. */
    public SnowflakeConnectionOptions(String url) {
        super(PREFIX, url);
    }

    /**
     * Reads a JDBC URL and optional driver properties. AppRook pool settings are supplied
     * separately to the pool constructor.
     * @param config object with a string url and an optional properties object
     * @return JDBC settings for the Snowflake connection pool
     */
    public static SnowflakeConnectionOptions fromJson(JsonObject config) {
        Objects.requireNonNull(config, "Snowflake configuration is required");
        if (!(config.getValue("url") instanceof String url)) {
            throw new IllegalArgumentException("Snowflake url must be a string");
        }
        var options = new SnowflakeConnectionOptions(url);
        options.buildURL();
        options.validateEndpoint();
        Object value = config.getValue("properties");
        if (value == null) return options;
        if (!(value instanceof JsonObject || value instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("Snowflake properties must be an object");
        }
        JsonObject settings = config.getJsonObject("properties");
        Properties properties = new Properties();
        var names = new HashSet<String>();
        for (String name : settings.fieldNames()) {
            if (name.isBlank() || !names.add(name.toUpperCase(Locale.ROOT))) {
                throw new IllegalArgumentException("Snowflake property names must be nonempty and unique ignoring case");
            }
            Object setting = settings.getValue(name);
            if (!(setting instanceof String || setting instanceof Number || setting instanceof Boolean)) {
                throw new IllegalArgumentException("Snowflake properties must be strings, numbers or booleans");
            }
            properties.setProperty(name, setting.toString());
        }
        options.setConfigurationProperties(properties);
        return options;
    }

    @Override
    protected String driverPropertyName(String name) {
        if ("user".equalsIgnoreCase(name)) return "user";
        if ("password".equalsIgnoreCase(name)) return "password";
        return name;
    }

    void validateEndpoint() {
        String url = getConnectionURL();
        if (url.equals(AUTO_URL) || url.startsWith(AUTO_URL + "?")) return;
        if (url.startsWith(PREFIX + "//")) {
            try {
                URI endpoint = URI.create(url.substring("jdbc:".length()));
                String authority = endpoint.getRawAuthority();
                String path = endpoint.getRawPath();
                // Underscored account names can be valid for PrivateLink, even when URI.getHost() is null.
                if (authority != null && authority.matches("[A-Za-z0-9._-]+(?::[0-9]+)?")
                        && (path.isEmpty() || path.equals("/")) && endpoint.getRawFragment() == null) {
                    return;
                }
            } catch (IllegalArgumentException malformed) {
                // Keep malformed URLs and their query values out of the callback error.
            }
        }
        throw new IllegalArgumentException("Supply a Snowflake JDBC endpoint or jdbc:snowflake:auto");
    }
}
