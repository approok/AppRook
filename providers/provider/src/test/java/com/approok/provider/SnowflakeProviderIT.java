package com.approok.provider;

import static com.approok.provider.EmbeddedDataSourceTest.success;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.json.JsonObject;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.snowflake.SnowflakeConnectionOptions;
import com.approok.provider.snowflake.SnowflakeConnectionPool;
import com.approok.provider.snowflake.SnowflakeProvider;

/** Runs read-only SQL against an explicitly configured Snowflake test account. */
@Timeout(45)
class SnowflakeProviderIT {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void builderExecutesBoundOrderedPages(boolean prefill) throws Exception {
        String configFile = System.getenv("APPROOK_IT_SNOWFLAKE_CONFIG");
        if (configFile == null || configFile.isBlank()) {
            throw new IllegalStateException("Set APPROOK_IT_SNOWFLAKE_CONFIG to a Snowflake test configuration file");
        }
        var config = new JsonObject(Files.readString(Path.of(configFile)));
        JsonObject settings = verifyLiveConfiguration(config);
        try (var pool = new SnowflakeConnectionPool(null, SnowflakeConnectionOptions.fromJson(config), 1, prefill)) {
            SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.Snowflake).setSqlConnectionPool(pool)::build);
            assertInstanceOf(SnowflakeProvider.class, provider);
            assertEquals(prefill ? 1 : 0, pool.getAvailableConnections().size());
            String sessionQuery = """
                    SELECT CURRENT_USER() AS IT_USER, CURRENT_ROLE() AS IT_ROLE,
                           CURRENT_WAREHOUSE() AS IT_WH, CURRENT_DATABASE() AS IT_DB,
                           CURRENT_SCHEMA() AS IT_SCHEMA
                    """;
            QueryResult session = success(handler -> provider.executeQuery(sessionQuery, handler));
            JsonObject active = session.toJsonArray().getFirst();
            assertSessionValue(settings, "user", active, "IT_USER");
            assertSessionValue(settings, "role", active, "IT_ROLE");
            assertSessionValue(settings, "warehouse", active, "IT_WH");
            assertSessionValue(settings, "db", active, "IT_DB");
            assertSessionValue(settings, "schema", active, "IT_SCHEMA");

            String query = "SELECT column1 AS ID FROM VALUES (3), (1), (2) WHERE column1 >= ? ORDER BY ID";
            QueryResult first = success(handler -> provider.executeQuery(query, 0, 1, QueryParameter.of(2), handler));
            QueryResult second = success(handler -> provider.executeQuery(query, 1, 1, QueryParameter.of(2), handler));
            assertEquals(1, first.toJsonArray().size());
            assertEquals(1, second.toJsonArray().size());
            assertEquals(2, first.toJsonArray().getFirst().getInteger("ID"));
            assertEquals(3, second.toJsonArray().getFirst().getInteger("ID"));
            assertEquals(1, pool.getAvailableConnections().size());
            assertEquals(0, pool.getAllocatedConnectionCount());
        }
        System.out.printf("Snowflake live smoke passed (prefill=%s, page IDs=2,3, pool closed)%n", prefill);
    }

    private static JsonObject verifyLiveConfiguration(JsonObject config) {
        String url = config.getString("url", "");
        assertTrue(url.startsWith("jdbc:snowflake://"), "Use an explicit Snowflake account URL");
        URI endpoint;
        try {
            endpoint = URI.create(url.substring("jdbc:".length()));
        } catch (IllegalArgumentException malformed) {
            throw new AssertionError("Use a valid Snowflake account URL");
        }
        String host = endpoint.getHost();
        assertTrue(host != null && host.toLowerCase(Locale.ROOT).endsWith(".snowflakecomputing.com")
                        && !host.equalsIgnoreCase("my-org-my-account.snowflakecomputing.com")
                        && (endpoint.getPort() == -1 || endpoint.getPort() == 443)
                        && endpoint.getRawUserInfo() == null && endpoint.getRawQuery() == null
                        && endpoint.getRawFragment() == null,
                "Use the test account host on port 443 with all parameters in properties");

        JsonObject settings = config.getJsonObject("properties");
        assertNotNull(settings, "Snowflake integration properties are required");
        assertTrue("SNOWFLAKE_JWT".equals(settings.getString("authenticator")), "Use key-pair authentication");
        assertTrue(Boolean.TRUE.equals(settings.getValue("ssl"))
                        && Boolean.FALSE.equals(settings.getValue("ocspFailOpen")),
                "Enable TLS and fail closed on OCSP verification");
        assertFalse(settings.fieldNames().stream().anyMatch(name ->
                        name.equalsIgnoreCase("insecureMode") || name.equalsIgnoreCase("disableOCSPChecks")),
                "Remove TLS verification bypass properties");
        return settings;
    }

    private static void assertSessionValue(JsonObject settings, String name, JsonObject active, String column) {
        String expected = settings.getString(name);
        assertTrue(expected != null && expected.equalsIgnoreCase(active.getString(column)),
                "Snowflake session does not match the configured " + name);
    }
}
