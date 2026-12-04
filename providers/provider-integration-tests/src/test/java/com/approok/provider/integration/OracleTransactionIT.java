package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.SQLTransaction;
import com.approok.provider.core.sql.SQLUpdateResult;
import com.approok.provider.core.sql.TransactionOutcome;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.provider.oracle.OracleConnectionPool;
import com.approok.provider.oracle.OracleProvider;

/** Runs the shared transaction contract with Oracle JDBC connections. */
class OracleTransactionIT extends TransactionContract {

    /** Creates an oracle transaction it with default field values. */
    OracleTransactionIT() {
    }
    /** Selects the real Oracle server. */
    @Override SqlDatabase engine() { return SqlDatabase.ORACLE; }

    /**
     * Checks queries, commit, and rollback through a builder-configured Oracle pool.
     *
     * @param preInitialize whether to warm the pool
     * @param typedEndpoint whether to select the endpoint using typed settings
     * @throws Exception if setup or a database operation fails
     */
    @ParameterizedTest(name = "preInitialize={0}, typedEndpoint={1}")
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void builderRunsQueriesCommitAndRollbackWithItsConfiguredPool(boolean preInitialize, boolean typedEndpoint)
            throws Exception {
        var options = typedEndpoint ? database().oracleEasyConnectOptions(oraclePooled())
                : database().oracleOptions(oraclePooled());
        assumeTrue(options != null, "Typed endpoints require a simple host:port/service Easy Connect URL");
        String table = "wlt_b_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String insert = "insert into " + table + " (id, amount) values (?, ?)";
        try (var observer = database().connect(); var statement = observer.createStatement()) {
            observer.setAutoCommit(true);
            statement.executeUpdate("create table " + table + " (id integer primary key, amount integer not null)");
            try (var pool = new OracleConnectionPool(null, options, 1, preInitialize)) {
                SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                        .setConnectionType(ConnectionType.Oracle)
                        .setSqlConnectionPool(pool)
                        .withDefaultColumnLetterCase(LetterCaseType.LOWER)::build);
                assertInstanceOf(OracleProvider.class, provider);
                assertSame(pool, provider.getConnectionPool());
                assertEquals(preInitialize ? 1 : 0, pool.getAvailableConnections().size());
                QueryResult standalone = success(handler -> provider.executeQuery(
                        "select cast(? as number(10)) as answer, sys_context('USERENV', 'SID') as sid from dual",
                        QueryParameter.of(41), handler));
                var row = standalone.toJsonArray().getFirst();
                assertEquals(41, row.getInteger("answer"));
                String sid = row.getString("sid");
                assertNotNull(sid);

                SQLUpdateResult committed = success(handler -> provider.withTransaction((transaction, completion) ->
                        transaction.executeUpdate(insert, QueryParameter.of(1, 19), result -> {
                            if (result.succeeded()) completion.tryComplete(result.result());
                            else completion.tryFail(result.cause());
                        }), handler));
                assertEquals(1, committed.getAffectedRowCount());
                assertObservedAmount(statement, table, 19);

                SQLTransaction transaction = success(provider::beginTransaction);
                try {
                    QueryResult session = success(handler -> transaction.executeQuery(
                            "select sys_context('USERENV', 'SID') as sid from dual", handler));
                    assertEquals(sid, session.toJsonArray().getFirst().getString("sid"));
                    SQLUpdateResult updated = success(handler -> transaction.executeUpdate(
                            "update " + table + " set amount = ? where id = 1", QueryParameter.of(99), handler));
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
                statement.executeUpdate("drop table " + table + " purge");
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
