package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.postgresql.PgSQLConnectionPool;
import com.approok.provider.postgresql.PgSQLProvider;

/** Runs the shared transaction contract on PostgreSQL. */
class PostgreSQLTransactionIT extends TransactionContract {

    /** Creates a postgre SQL transaction it with default field values. */
    PostgreSQLTransactionIT() {
    }
    /** Selects the real PostgreSQL server. */
    @Override SqlDatabase engine() { return SqlDatabase.POSTGRESQL; }

    /**
     * Checks that PostgreSQL queries and transaction work go through the configured pool.
     *
     * @param preInitialize whether to warm the pool before checking out a connection
     * @throws Exception if setup or a database operation fails
     */
    @ParameterizedTest(name = "preInitialize={0}")
    @ValueSource(booleans = {false, true})
    void builderUsesConfiguredPoolForQueriesAndTransactions(boolean preInitialize) throws Exception {
        String query = "select cast(? as integer) as answer, pg_backend_pid() as session_id";
        try (var pool = new PgSQLConnectionPool(null, database().postgresqlOptions(), 1, preInitialize)) {
            SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.PostgreSQL)
                    .setSqlConnectionPool(pool)::build);
            assertInstanceOf(PgSQLProvider.class, provider);
            assertSame(pool, provider.getConnectionPool());
            assertEquals(preInitialize ? 1 : 0, pool.getAvailableConnections().size());

            QueryResult standalone = success(handler -> provider.executeQuery(query, QueryParameter.of(41), handler));
            var standaloneRow = standalone.toJsonArray().getFirst();
            assertEquals(41, standaloneRow.getInteger("answer"));

            QueryResult managed = success(handler -> provider.withTransaction((transaction, completion) -> {
                transaction.executeQuery(query, QueryParameter.of(42), result -> {
                    if (result.succeeded()) {
                        completion.tryComplete(result.result());
                    } else {
                        completion.tryFail(result.cause());
                    }
                });
            }, handler));
            var managedRow = managed.toJsonArray().getFirst();
            assertEquals(42, managedRow.getInteger("answer"));
            assertEquals(standaloneRow.getInteger("session_id"), managedRow.getInteger("session_id"));
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertEquals(1, pool.getAvailableConnections().size());
        }
    }
}
