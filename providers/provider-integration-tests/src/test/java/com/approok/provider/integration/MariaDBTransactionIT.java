package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.security.cert.CertificateException;
import java.sql.Statement;
import java.util.UUID;
import javax.net.ssl.SSLPeerUnverifiedException;

import org.junit.jupiter.api.Test;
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
import com.approok.provider.mariadb.MariaDbConnectionPool;
import com.approok.provider.mariadb.MariaDbProvider;

/**
 * Exercises transaction and TLS behavior against a configured MariaDB instance.
 */
class MariaDBTransactionIT extends TransactionContract {

    /** Creates the MariaDB transaction and TLS test fixture. */
    MariaDBTransactionIT() {
    }

    @Override SqlDatabase engine() { return SqlDatabase.MARIADB; }

    /**
     * Exercises the shared transaction contract with a MariaDB pool configured through the
     * builder.
     *
     * @param typed whether to use typed endpoint settings instead of an explicit JDBC URL
     * @param preInitialize whether to warm the pool before the exercise
     * @throws Exception if setup or a database operation fails
     */
    @ParameterizedTest(name = "typed={0}, preInitialize={1}")
    @CsvSource({"true,false", "true,true", "false,false", "false,true"})
    void builderPreservesTransactionsAndPoolReuse(boolean typed, boolean preInitialize) throws Exception {
        String table = "wlt_maria_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        String update = "update " + table + " set amount = ? where id = 1";
        try (var observer = database().connect(); Statement statement = observer.createStatement()) {
            statement.executeUpdate("create table " + table + " (id integer primary key, amount integer not null) engine=InnoDB");
            try (var pool = new MariaDbConnectionPool(null, database().mariaDbOptions(typed), 1, preInitialize)) {
                statement.executeUpdate("insert into " + table + " values (1, 10), (2, 20), (3, 30)");
                SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                        .setConnectionType(ConnectionType.MariaDB)
                        .setSqlConnectionPool(pool)::build);
                assertInstanceOf(MariaDbProvider.class, provider);
                assertSame(pool, provider.getConnectionPool());
                assertEquals(preInitialize ? 1 : 0, pool.getAvailableConnections().size());

                QueryResult query = success(handler -> provider.executeQuery(
                        "select cast(? as signed) as answer, cast(connection_id() as char) as sid",
                        QueryParameter.of(41), handler));
                var standalone = query.toJsonArray().getFirst();
                assertEquals(41, standalone.getInteger("answer"));
                QueryResult page = success(handler -> provider.executeQuery(
                        "select id from " + table + " order by id desc", 1L, 1L, handler));
                assertEquals(1, page.toJsonArray().size());
                assertEquals(2, page.toJsonArray().getFirst().getInteger("id"));

                SQLUpdateResult committed = success(handler -> provider.withTransaction((tx, completion) ->
                        tx.executeUpdate(update, QueryParameter.of(19), result -> {
                            if (result.succeeded()) completion.tryComplete(result.result());
                            else completion.tryFail(result.cause());
                        }), handler));
                assertEquals(1, committed.getAffectedRowCount());
                assertObservedAmount(statement, table, 19);

                SQLTransaction transaction = success(provider::beginTransaction);
                try {
                    QueryResult session = success(handler -> transaction.executeQuery(engine().sessionSql, handler));
                    assertEquals(standalone.getString("sid"), session.toJsonArray().getFirst().getString("sid"));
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

    /**
     * Checks that the builder connects using the trusted CA and matching server name.
     *
     * @throws Exception if setup or a database operation fails
     */
    @Test
    void builderNegotiatesTlsWithTheConfiguredCaAndHostName() throws Exception {
        assumeTrue(database().mariaDbTlsCa() != null, "Set APPROOK_IT_MARIADB_TLS_CA for the verified TLS fixture");
        var options = database().mariaDbOptions(true);
        assertEquals("verify-full", options.getConfigurationProperties().getProperty("sslMode"));
        try (var pool = new MariaDbConnectionPool(null, options, 1, true)) {
            SQLProvider provider = success(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.MariaDB)
                    .setSqlConnectionPool(pool)::build);
            QueryResult result = success(handler -> provider.executeQuery("show session status like 'Ssl_cipher'", handler));
            assertFalse(result.toJsonArray().getFirst().getString("Value").isBlank());
        }
    }

    /**
     * Checks that a certificate for a different host is rejected.
     *
     * @throws Exception if the test cannot configure or open the connection
     */
    @Test
    void builderRejectsACertificateForAnotherHost() throws Exception {
        String wrongHost = SqlTestSettings.SYSTEM.environment("MARIADB_TLS_WRONG_HOST");
        assumeTrue(database().mariaDbTlsCa() != null && wrongHost != null && !wrongHost.isBlank(),
                "Set the CA and an alternate host that resolves to the same test listener");
        var options = database().mariaDbOptions(true);
        assertEquals("verify-full", options.getConfigurationProperties().getProperty("sslMode"));
        options.setHost(wrongHost);
        try (var pool = new MariaDbConnectionPool(null, options, 1, true)) {
            var failed = await(DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.MariaDB)
                    .setSqlConnectionPool(pool)::build);
            assertTrue(failed.failed(), "Expected verified TLS to reject the alternate host");
            assertTrue(contains(failed.cause(), error -> error instanceof SSLPeerUnverifiedException
                    || error instanceof CertificateException), () -> "Expected a certificate failure: " + failed.cause());
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertTrue(pool.getAvailableConnections().isEmpty());
        }
    }

    private static void assertObservedAmount(Statement statement, String table, int expected) throws Exception {
        try (var rows = statement.executeQuery("select amount from " + table + " where id = 1")) {
            assertTrue(rows.next());
            assertEquals(expected, rows.getInt(1));
        }
    }
}
