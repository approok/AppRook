package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.SQLTransaction;
import com.approok.provider.core.sql.SQLUpdateResult;
import com.approok.provider.core.sql.TransactionOutcome;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.yugabytedb.YgSQLConnectionPool;
import com.approok.provider.yugabytedb.YgSQLProvider;

/** Runs the shared transaction contract on YugabyteDB YSQL. */
class YugabyteDBTransactionIT extends TransactionContract {

    /** Creates a yugabyte db transaction it with default field values. */
    YugabyteDBTransactionIT() {
    }
    /** Selects the real YugabyteDB YSQL server. */
    @Override SqlDatabase engine() { return SqlDatabase.YUGABYTEDB; }

    /**
     * Checks queries, commit, and rollback through a builder-configured YugabyteDB pool.
     *
     * @param preInitialize whether to warm the pool before checking out a connection
     * @throws Exception if setup or a database operation fails
     */
    @ParameterizedTest(name = "preInitialize={0}")
    @ValueSource(booleans = {false, true})
    void builderRunsQueriesCommitAndRollbackWithItsConfiguredPool(boolean preInitialize) throws Exception {
        String table = "wlt_b_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String update = "update " + table + " set amount = ? where id = 1";
        String sessionQuery = "select pg_backend_pid() as sid";
        try (var observer = database().connect(); var statement = observer.createStatement()) {
            observer.setAutoCommit(true);
            statement.executeUpdate("create table " + table + " (id integer primary key, amount integer not null)");
            try (var pool = new YgSQLConnectionPool(null, database().yugabyteOptions(), 1, preInitialize)) {
                statement.executeUpdate("insert into " + table + " (id, amount) values (1, 10)");
                SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                        .setConnectionType(ConnectionType.YugaByteDB)
                        .setSqlConnectionPool(pool)::build);
                assertInstanceOf(YgSQLProvider.class, provider);
                assertSame(pool, provider.getConnectionPool());
                assertEquals(preInitialize ? 1 : 0, pool.getAvailableConnections().size());

                QueryResult standalone = success(handler -> provider.executeQuery(
                        "select cast(? as integer) as answer, pg_backend_pid() as sid", QueryParameter.of(41), handler));
                var row = standalone.toJsonArray().getFirst();
                assertEquals(41, row.getInteger("answer"));

                SQLUpdateResult committed = success(handler -> provider.withTransaction((transaction, completion) ->
                        transaction.executeUpdate(update, QueryParameter.of(19), result -> {
                            if (result.succeeded()) completion.tryComplete(result.result());
                            else completion.tryFail(result.cause());
                        }), handler));
                assertEquals(1, committed.getAffectedRowCount());
                assertObservedAmount(statement, table, 19);

                SQLTransaction transaction = success(provider::beginTransaction);
                try {
                    QueryResult session = success(handler -> transaction.executeQuery(sessionQuery, handler));
                    assertEquals(row.getInteger("sid"), session.toJsonArray().getFirst().getInteger("sid"));
                    SQLUpdateResult updated = success(handler -> transaction.executeUpdate(update, QueryParameter.of(99), handler));
                    assertEquals(1, updated.getAffectedRowCount());
                    assertObservedAmount(statement, table, 19);
                    assertEquals(TransactionOutcome.ROLLED_BACK, success(transaction::rollback));
                    assertObservedAmount(statement, table, 19);
                } finally {
                    success(transaction::closeAsync);
                }
                assertEquals(0, pool.getAllocatedConnectionCount());
                assertEquals(1, pool.getAvailableConnections().size());
            } finally {
                statement.executeUpdate("drop table " + table);
            }
        }
    }

    private static void assertObservedAmount(Statement statement, String table, int expected) throws SQLException {
        try (var rows = statement.executeQuery("select amount from " + table + " where id = 1")) {
            assertTrue(rows.next());
            assertEquals(expected, rows.getInt(1));
        }
    }
}
