package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.postgresql.PgSQLConnectionOptions;
import com.approok.provider.postgresql.PgSQLConnectionPool;
import com.approok.provider.postgresql.PgSQLProvider;

/** Verifies the runtime classpath of a consumer that depends on the base provider. */
class OptionalDataSourcePackageTest {
    @ParameterizedTest
    @CsvSource({
            "DuckDB, duckdb, DuckDbProvider",
            "H2, h2, H2Provider",
            "ClickHouse, clickhouse, ClickHouseProvider",
            "CockroachDB, cockroachdb, CockroachDbProvider",
            "BigQuery, bigquery, BigQueryProvider",
            "Snowflake, snowflake, SnowflakeProvider"
    })
    void sqlAdaptersAreOptIn(ConnectionType type, String module, String className) throws Exception {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("com.approok.provider." + module + "." + className));
        var postgres = new PgSQLConnectionOptions().setHost("127.0.0.1").setPort(5432).setDatabase("unused");
        try (var pool = new PgSQLConnectionPool(null, postgres, 1, false)) {
            var builder = DataSourceProviderBuilder.sqlProvider().setSqlConnectionPool(pool);
            assertInstanceOf(PgSQLProvider.class, TransactionContract.success(
                    builder.setConnectionType(ConnectionType.PostgreSQL)::build));
            var missing = TransactionContract.await(builder.setConnectionType(type)::build);
            assertInstanceOf(IllegalStateException.class, missing.cause());
            assertTrue(missing.cause().getMessage().contains("provider-" + module));
        }
    }

    @Test
    void clickHouseDriverIsAbsentWithoutItsAdapter() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.clickhouse.jdbc.ClickHouseDriver"));
    }

    @Test
    void googleDriverIsAbsentWithoutTheBigQueryAdapter() {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.google.cloud.bigquery.jdbc.BigQueryDriver"));
    }

    @Test
    void snowflakeDriverIsAbsentWithoutItsAdapter() {
        assertThrows(ClassNotFoundException.class,
                () -> Class.forName("net.snowflake.client.api.driver.SnowflakeDriver"));
    }

    @Test
    void noSqlBuilderReportsAbsentCassandraAdapterAndDriver() throws Exception {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.datastax.oss.driver.api.core.CqlSession"));
        var missing = TransactionContract.await(DataSourceProviderBuilder.noSqlProvider()
                .setConnectionType(ConnectionType.Cassandra)::build);
        assertInstanceOf(IllegalStateException.class, missing.cause());
        assertTrue(missing.cause().getMessage().contains("provider-cassandra"));
    }
}
