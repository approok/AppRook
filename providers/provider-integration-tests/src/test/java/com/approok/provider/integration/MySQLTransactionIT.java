package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.mysql.MySQLConnectionPool;
import com.approok.provider.mysql.MySQLProvider;

/** Runs the shared transaction contract on MySQL. */
class MySQLTransactionIT extends TransactionContract {

    /** Creates a my SQL transaction it with default field values. */
    MySQLTransactionIT() {
    }
    /** Selects the real MySQL server. */
    @Override SqlDatabase engine() { return SqlDatabase.MYSQL; }

    /**
     * Checks MySQL queries and transaction outcomes through the configured pool.
     *
     * @param preInitialize whether to warm the pool before checking out a connection
     * @throws Exception if setup or a database operation fails
     */
    @ParameterizedTest(name = "preInitialize={0}")
    @ValueSource(booleans = {false, true})
    void builderUsesConfiguredPoolForQueriesAndTransactions(boolean preInitialize) throws Exception {
        String query = "select cast(? as signed) as answer, cast(connection_id() as char) as session_id";
        try (var pool = new MySQLConnectionPool(null, database().mysqlOptions(), 1, preInitialize)) {
            SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.MySQL)
                    .setSqlConnectionPool(pool)::build);
            assertInstanceOf(MySQLProvider.class, provider);
            assertSame(pool, provider.getConnectionPool());
            assertEquals(preInitialize ? 1 : 0, pool.getAvailableConnections().size());

            QueryResult standalone = success(handler -> provider.executeQuery(query, QueryParameter.of(41), handler));
            var standaloneRow = standalone.toJsonArray().getFirst();
            assertEquals(41, standaloneRow.getInteger("answer"));
            String sessionId = standaloneRow.getString("session_id");
            assertNotNull(sessionId);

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
            assertEquals(sessionId, managedRow.getString("session_id"));
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertEquals(1, pool.getAvailableConnections().size());
        }
    }
}
