package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.postgresql.PgSQLConnectionOptions;
import com.approok.provider.postgresql.PgSQLConnectionPool;
import com.approok.provider.postgresql.PgSQLProvider;

/**
 * Checks how the optional SQLite integration is loaded by provider builders.
 */
class OptionalSQLiteDependencyTest {

    /** Creates the optional SQLite dependency test fixture. */
    OptionalSQLiteDependencyTest() {
    }

    /**
     * Verifies that an unrelated provider can build without the SQLite classes.
     *
     * @throws Exception if the isolated class loader or builder fails to initialize
     */
    @Test
    void downstreamBuilderDoesNotRequireSQLiteOnItsClasspath() throws Exception {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("com.approok.provider.sqlite.SQLiteProvider"));
        assertThrows(ClassNotFoundException.class, () -> Class.forName("org.sqlite.JDBC"));

        var options = new PgSQLConnectionOptions().setHost("127.0.0.1").setPort(5432).setDatabase("unused");
        try (var pool = new PgSQLConnectionPool(null, options, 1, false)) {
            var builder = DataSourceProviderBuilder.sqlProvider().setSqlConnectionPool(pool);
            assertInstanceOf(PgSQLProvider.class, TransactionContract.success(
                    builder.setConnectionType(ConnectionType.PostgreSQL)::build));

            var missing = TransactionContract.await(builder.setConnectionType(ConnectionType.SQLite)::build);
            assertTrue(missing.failed());
            assertInstanceOf(IllegalStateException.class, missing.cause());
            assertTrue(missing.cause().getMessage().contains("provider-sqlite"));

            assertInstanceOf(PgSQLProvider.class, TransactionContract.success(
                    builder.setConnectionType(ConnectionType.PostgreSQL)::build));
        }
    }
}
