package com.approok.provider.bigquery;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.JdbcUrlConnectionOptions;

/** BigQuery JDBC URL and driver options. Configure them before opening the pool. */
public final class BigQueryConnectionOptions extends JdbcUrlConnectionOptions {
    private static final long serialVersionUID = 1L;
    private static final String URL_PREFIX = "jdbc:bigquery://";
    private static final Pattern PARENTHESIZED_PARTNER_TOKEN = Pattern.compile(
            "(?i)(?:^|(?<=;))PartnerToken=\\s*\\([^)]*\\)(?=\\s*(?:;|$))");

    /** Creates settings for a BigQuery JDBC URL. */
    public BigQueryConnectionOptions(String url) {
        super(URL_PREFIX, url);
    }

    /**
     * Reads the JDBC URL and optional driver properties from application configuration.
     * AppRook pool settings are supplied separately to the pool constructor.
     * @param config object with a string `url` and optional `properties` object
     * @return JDBC settings for the BigQuery connection pool
     */
    public static BigQueryConnectionOptions fromJson(JsonObject config) {
        Objects.requireNonNull(config, "BigQuery configuration is required");
        if (!(config.getValue("url") instanceof String url)) {
            throw new IllegalArgumentException("BigQuery url must be a string");
        }
        var options = new BigQueryConnectionOptions(url);
        options.buildURL();
        Object value = config.getValue("properties");
        if (value == null) {
            options.validateDriverProperties();
            return options;
        }
        if (!(value instanceof JsonObject || value instanceof Map<?, ?>)) {
            throw new IllegalArgumentException("BigQuery properties must be an object");
        }
        JsonObject driverSettings = config.getJsonObject("properties");
        Properties properties = new Properties();
        for (String name : driverSettings.fieldNames()) {
            requirePropertyName(name);
            Object setting = driverSettings.getValue(name);
            if (!(setting instanceof String || setting instanceof Number || setting instanceof Boolean)) {
                throw new IllegalArgumentException("BigQuery property " + name + " must be a string, number or boolean");
            }
            properties.setProperty(name, setting.toString());
        }
        options.setConfigurationProperties(properties);
        options.validateDriverProperties();
        return options;
    }

    String driverUrl() {
        StringBuilder url = new StringBuilder(getConnectionURL());
        Properties properties = driverProperties();
        for (String name : properties.stringPropertyNames()) {
            String value = properties.getProperty(name);
            if (!value.isEmpty()) {
                url.append(';').append(name).append('=')
                        .append(URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"));
            }
        }
        return url.toString();
    }

    void validateDriverProperties() {
        var names = new HashSet<String>();
        String url = getConnectionURL();
        int optionsStart = url.indexOf(';');
        if (optionsStart >= 0) {
            String urlOptions = url.substring(optionsStart + 1);
            // The driver allows literal semicolons inside a parenthesized PartnerToken.
            var partner = PARENTHESIZED_PARTNER_TOKEN.matcher(urlOptions);
            while (partner.find()) addPropertyName(names, "PartnerToken");
            for (String option : partner.replaceAll("").split(";")) {
                if (option.isBlank()) continue;
                int equals = option.indexOf('=');
                if (equals < 0) throw new IllegalArgumentException("BigQuery URL properties must use name=value");
                addPropertyName(names, option.substring(0, equals).strip());
            }
        }
        for (String name : driverProperties().stringPropertyNames()) addPropertyName(names, name);
    }

    String metadataUrl() {
        String endpoint = getConnectionURL().split(";", 2)[0].substring(URL_PREFIX.length());
        boolean hasScheme = endpoint.contains("://");
        try {
            URI uri = URI.create(hasScheme ? endpoint : "https://" + endpoint);
            if (uri.getHost() == null) return URL_PREFIX;
            String authority = uri.getRawAuthority();
            return URL_PREFIX + (hasScheme ? uri.getScheme() + "://" : "")
                    + authority.substring(authority.lastIndexOf('@') + 1) + uri.getRawPath();
        } catch (IllegalArgumentException malformedEndpoint) {
            return URL_PREFIX;
        }
    }

    private static void addPropertyName(Set<String> names, String name) {
        requirePropertyName(name);
        if (!names.add(name.toUpperCase(Locale.ROOT))) {
            throw new IllegalArgumentException("Duplicate BigQuery property: " + name);
        }
    }

    private static void requirePropertyName(String name) {
        if (!name.matches("[A-Za-z][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid BigQuery property name");
        }
    }
}
