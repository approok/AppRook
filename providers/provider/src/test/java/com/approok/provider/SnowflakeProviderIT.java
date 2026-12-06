package com.approok.provider;

import static com.approok.provider.EmbeddedDataSourceTest.success;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import java.nio.file.Files;
import java.nio.file.Path;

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
        try (var pool = new SnowflakeConnectionPool(null, SnowflakeConnectionOptions.fromJson(config), 1, prefill)) {
            SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.Snowflake).setSqlConnectionPool(pool)::build);
            assertInstanceOf(SnowflakeProvider.class, provider);
            assertEquals(prefill ? 1 : 0, pool.getAvailableConnections().size());
            String query = "SELECT column1 AS ID FROM VALUES (3), (1), (2) WHERE column1 >= ? ORDER BY ID";
            QueryResult first = success(handler -> provider.executeQuery(query, 0, 1, QueryParameter.of(2), handler));
            QueryResult second = success(handler -> provider.executeQuery(query, 1, 1, QueryParameter.of(2), handler));
            assertEquals(2, first.toJsonArray().getFirst().getInteger("ID"));
            assertEquals(3, second.toJsonArray().getFirst().getInteger("ID"));
            assertEquals(1, pool.getAvailableConnections().size());
            assertEquals(0, pool.getAllocatedConnectionCount());
        }
    }
}
