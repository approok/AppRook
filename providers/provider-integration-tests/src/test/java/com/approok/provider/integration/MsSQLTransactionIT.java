package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.security.cert.CertificateException;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.SQLProviderBuilder;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.mssql.MsSQLConnectionPool;
import com.approok.provider.mssql.MsSQLProvider;

/** Runs the shared transaction contract on Microsoft SQL Server. */
class MsSQLTransactionIT extends TransactionContract {

    /** Creates an in milliseconds SQL transaction it with default field values. */
    MsSQLTransactionIT() {
    }
    /** Selects the real SQL Server. */
    @Override SqlDatabase engine() { return SqlDatabase.MSSQL; }

    /**
     * Checks SQL Server queries and transaction outcomes through the configured pool.
     *
     * @param preInitialize whether to warm the pool before checking out a connection
     * @throws Exception if setup or a database operation fails
     */
    @ParameterizedTest(name = "preInitialize={0}")
    @ValueSource(booleans = {false, true})
    void builderUsesConfiguredPoolForQueriesAndTransactions(boolean preInitialize) throws Exception {
        String query = "select cast(? as int) as answer, cast(@@spid as varchar(32)) as session_id";
        try (var pool = new MsSQLConnectionPool(null, database().mssqlOptions(), 1, preInitialize)) {
            SQLProvider provider = success(builder(pool)::build);
            assertInstanceOf(MsSQLProvider.class, provider);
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

    /**
     * Checks that ordered paging can continue through the final partial page to an empty result.
     *
     * @throws Exception if setup or a database operation fails
     */
    @Test
    void orderedPaginationReturnsFirstNextPartialAndEmptyPages() throws Exception {
        String query = """
                select id from (values (4), (1), (5), (2), (3)) as fixture(id)
                where id > ? order by id
                """;
        var filter = QueryParameter.of(0);
        try (var pool = new MsSQLConnectionPool(null, database().mssqlOptions(), 1, false)) {
            SQLProvider provider = success(builder(pool)::build);
            assertEquals(List.of(1, 2), ids(success(handler -> provider.executeQuery(query, 2, filter, handler))));
            assertEquals(List.of(3, 4), ids(success(handler -> provider.executeQuery(query, 2, 2, filter, handler))));
            assertEquals(List.of(5), ids(success(handler -> provider.executeQuery(query, 4, 2, filter, handler))));
            assertEquals(List.of(), ids(success(handler -> provider.executeQuery(query, 5, 2, filter, handler))));
        }
    }

    /**
     * Checks SQL Server TLS identity verification through the provider builder.
     *
     * @throws Exception if setup or a database operation fails
     */
    @Test
    void builderVerifiesTlsServerIdentity() throws Exception {
        var options = database().mssqlOptions();
        var properties = options.getConfigurationProperties();
        String encrypt = properties.getProperty("encrypt", "true").toLowerCase(Locale.ROOT);
        assumeTrue(List.of("true", "yes", "mandatory").contains(encrypt)
                        && !Boolean.parseBoolean(properties.getProperty("trustServerCertificate")),
                "This case requires a SQL Server fixture configured for verified TLS");

        try (var pool = new MsSQLConnectionPool(null, options, 1, true)) {
            SQLProvider provider = success(builder(pool)::build);
            QueryResult queried = success(handler -> provider.executeQuery("select 1 as id", handler));
            assertEquals(List.of(1), ids(queried));
        }

        properties.setProperty("hostNameInCertificate", "unexpected-" + UUID.randomUUID() + ".certificate.invalid");
        try (var pool = new MsSQLConnectionPool(null, options, 1, true)) {
            var refused = await(builder(pool)::build);
            assertTrue(refused.failed(), "A mismatched TLS certificate identity must prevent pool initialization");
            assertTrue(contains(refused.cause(), CertificateException.class::isInstance),
                    "The callback must preserve the TLS certificate failure");
            assertEquals(0, pool.getAvailableConnections().size());
        }
    }

    private static SQLProviderBuilder builder(MsSQLConnectionPool pool) {
        return DataSourceProviderBuilder.sqlProvider()
                .setConnectionType(ConnectionType.MsSQL)
                .setSqlConnectionPool(pool);
    }

    private static List<Integer> ids(QueryResult query) {
        return query.toJsonArray().stream().map(row -> row.getInteger("id")).toList();
    }
}
