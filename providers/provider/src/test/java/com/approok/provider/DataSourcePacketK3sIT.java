package com.approok.provider;

import static com.approok.provider.EmbeddedDataSourceTest.await;
import static com.approok.provider.EmbeddedDataSourceTest.build;
import static com.approok.provider.EmbeddedDataSourceTest.success;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.sql.Connection;
import java.sql.SQLFeatureNotSupportedException;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.approok.provider.cassandra.CassandraConnectionOptions;
import com.approok.provider.cassandra.CassandraConnectionPool;
import com.approok.provider.cassandra.CassandraProvider;
import com.approok.provider.clickhouse.ClickHouseConnectionOptions;
import com.approok.provider.clickhouse.ClickHouseConnectionPool;
import com.approok.provider.cockroachdb.CockroachDbConnectionOptions;
import com.approok.provider.cockroachdb.CockroachDbConnectionPool;
import com.approok.provider.core.nosql.NoSQLProvider;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLOperationResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.SQLTransaction;
import com.approok.provider.core.sql.types.ConnectionType;
import com.datastax.oss.driver.api.core.CqlSession;
import com.datastax.oss.driver.api.core.cql.SimpleStatement;

/** Runs explicitly against three dedicated, disposable engines. */
@Timeout(60)
class DataSourcePacketK3sIT {
    @Test
    void clickHouseInsertsPagesAndRejectsJdbcTransactions() throws Exception {
        String url = required("APPROOK_IT_CLICKHOUSE_URL");
        var options = new ClickHouseConnectionOptions(url);
        options.setUser(required("APPROOK_IT_CLICKHOUSE_USER"));
        options.setPassword(required("APPROOK_IT_CLICKHOUSE_PASSWORD"));
        try (var pool = new ClickHouseConnectionPool(null, options, 2, true)) {
            SQLProvider provider = build(ConnectionType.ClickHouse, pool);
            String table = objectName();
            statement(provider, "CREATE TABLE " + table + "(id Int32, note String) ENGINE=MergeTree ORDER BY id");
            try {
                for (int id : List.of(5, 1, 3, 2, 4)) {
                    statement(provider, "INSERT INTO " + table + " VALUES (?, ?)", QueryParameter.of(id, "row-" + id));
                }
                assertEquals(List.of(1, 2), clickHousePage(provider, table, 0));
                assertEquals(List.of(3, 4), clickHousePage(provider, table, 2));
                assertEquals(List.of(5), clickHousePage(provider, table, 4));
                assertInstanceOf(SQLFeatureNotSupportedException.class,
                        EmbeddedDataSourceTest.<SQLTransaction>await(provider::beginTransaction).cause());
                var refused = EmbeddedDataSourceTest.<String>await(handler -> provider.withTransaction(
                        (tx, promise) -> promise.tryFail(new AssertionError("Transactional work started")), handler));
                assertInstanceOf(SQLFeatureNotSupportedException.class, refused.cause());
                assertInstanceOf(SQLFeatureNotSupportedException.class,
                        EmbeddedDataSourceTest.<List<SQLOperationResult>>await(handler -> provider.executeBatchStatement(
                                "INSERT INTO " + table + " VALUES (?, ?)", List.of(QueryParameter.of(6, "unused")),
                                1, false, handler)).cause());
                assertInstanceOf(SQLFeatureNotSupportedException.class,
                        EmbeddedDataSourceTest.<Connection>await(handler -> provider.getConnection(false, handler)).cause());
                assertEquals(List.of(5), clickHousePage(provider, table, 4));
                statement(provider, "ALTER TABLE " + table
                        + " UPDATE note = 'updated' WHERE id = 3 SETTINGS mutations_sync = 1");
                QueryResult changed = success(handler -> provider.executeQuery(
                        "SELECT note FROM " + table + " WHERE id = ?", 0, 1, QueryParameter.of(3), handler));
                assertEquals(List.of("updated"), changed.toJsonArray().stream().map(row -> row.getString("note")).toList());
                statement(provider, "ALTER TABLE " + table + " DELETE WHERE id = 3 SETTINGS mutations_sync = 1");
                assertEquals(List.of(4, 5), clickHousePage(provider, table, 2));
                assertEquals(0, pool.getAllocatedConnectionCount());
            } finally {
                statement(provider, "DROP TABLE " + table);
            }
        }
        options.setPassword("deliberately-invalid");
        try (var pool = new ClickHouseConnectionPool(null, options, 1, true)) {
            assertTrue(EmbeddedDataSourceTest.<SQLProvider>await(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.ClickHouse).setSqlConnectionPool(pool)::build).failed());
        }
    }

    @Test
    void cockroachBuilderCommitsRollsBackAndReturnsBothLeases() throws Exception {
        var options = new CockroachDbConnectionOptions(required("APPROOK_IT_COCKROACH_URL"));
        options.setUser(required("APPROOK_IT_COCKROACH_USER"));
        var driverProperties = new Properties();
        driverProperties.setProperty("connectTimeout", "5");
        options.setConfigurationProperties(driverProperties);
        try (var pool = new CockroachDbConnectionPool(null, options, 2, true)) {
            SQLProvider provider = build(ConnectionType.CockroachDB, pool);
            assertEquals(2, pool.getAvailableConnections().size());
            String table = objectName();
            statement(provider, "CREATE TABLE " + table + "(id INT4 PRIMARY KEY, note STRING)");
            try {
                assertEquals(1, EmbeddedDataSourceTest.write(provider, table, 2, "kept", true));
                EmbeddedDataSourceTest.write(provider, table, 3, "rolled back", false);
                QueryResult rows = success(handler -> provider.executeQuery(
                        "SELECT note FROM " + table + " WHERE id >= ? ORDER BY id", 0, 5, QueryParameter.of(1), handler));
                assertEquals(List.of("kept"), rows.toJsonArray().stream().map(row -> row.getString("note")).toList());
                statement(provider, "UPDATE " + table + " SET note = ? WHERE id = ?", QueryParameter.of("updated", 2));
                QueryResult changed = success(handler -> provider.executeQuery(
                        "SELECT note FROM " + table + " WHERE id = ?", 0, 1, QueryParameter.of(2), handler));
                assertEquals(List.of("updated"), changed.toJsonArray().stream().map(row -> row.getString("note")).toList());
                statement(provider, "DELETE FROM " + table + " WHERE id = ?", QueryParameter.of(2));
                QueryResult empty = success(handler -> provider.executeQuery("SELECT id FROM " + table, handler));
                assertTrue(empty.toJsonArray().isEmpty());
                assertEquals(2, pool.getAvailableConnections().size());
                assertEquals(0, pool.getAllocatedConnectionCount());
            } finally {
                statement(provider, "DROP TABLE " + table);
            }
        }
    }

    @Test
    void cassandraBuilderSharesSessionAndReadsNativeCqlPages() throws Exception {
        var options = new CassandraConnectionOptions(required("APPROOK_IT_CASSANDRA_HOST"),
                Integer.parseInt(required("APPROOK_IT_CASSANDRA_PORT")), required("APPROOK_IT_CASSANDRA_DC"));
        try (var pool = new CassandraConnectionPool(options)) {
            CassandraProvider provider = assertInstanceOf(CassandraProvider.class, success(
                    DataSourceProviderBuilder.noSqlProvider().setConnectionType(ConnectionType.Cassandra)
                            .setNoSQLConnectionPool(pool)::build));
            CqlSession session = success(provider::getConnection);
            assertSame(session, EmbeddedDataSourceTest.<CqlSession>success(provider::getConnection));
            provider.releaseConnection(session);
            assertFalse(session.isClosed());
            String keyspace = objectName();
            session.execute("CREATE KEYSPACE " + keyspace + " WITH replication = "
                    + "{'class': 'NetworkTopologyStrategy', '" + optionsDc() + "': 1}");
            try {
                String table = keyspace + ".events";
                session.execute("CREATE TABLE " + table
                        + "(tenant text, id int, note text, PRIMARY KEY(tenant, id))");
                var insert = session.prepare("INSERT INTO " + table + "(tenant, id, note) VALUES (?, ?, ?)");
                for (int id : List.of(3, 1, 4, 2, 5)) {
                    session.executeAsync(insert.bind("app", id, "log")).toCompletableFuture().get(10, TimeUnit.SECONDS);
                }
                var select = SimpleStatement.builder("SELECT id FROM " + table + " WHERE tenant = ? ORDER BY id")
                        .addPositionalValue("app").setPageSize(2).build();
                var page = session.executeAsync(select).toCompletableFuture().get(10, TimeUnit.SECONDS);
                List<Integer> sizes = new ArrayList<>();
                List<Integer> ids = new ArrayList<>();
                while (true) {
                    sizes.add(page.remaining());
                    page.currentPage().forEach(row -> ids.add(row.getInt("id")));
                    if (!page.hasMorePages()) break;
                    page = page.fetchNextPage().toCompletableFuture().get(10, TimeUnit.SECONDS);
                }
                assertEquals(List.of(2, 2, 1), sizes);
                assertEquals(List.of(1, 2, 3, 4, 5), ids);
                String key = " WHERE tenant = ? AND id = ?";
                session.execute("UPDATE " + table + " SET note = ?" + key, "updated", "app", 3);
                String read = "SELECT note FROM " + table + key;
                assertEquals("updated", session.execute(read, "app", 3).one().getString("note"));
                session.execute("DELETE FROM " + table + key, "app", 3);
                assertNull(session.execute(read, "app", 3).one());
            } finally {
                session.execute("DROP KEYSPACE " + keyspace);
            }
            var close = pool.closeAsync().toCompletableFuture();
            pool.closeAsync().toCompletableFuture().get(15, TimeUnit.SECONDS);
            close.get(15, TimeUnit.SECONDS);
            assertTrue(session.isClosed());
            assertTrue(EmbeddedDataSourceTest.<CqlSession>await(provider::getConnection).failed());
        }
    }

    @Test
    void cassandraUnreachableContactPointReportsBuildFailure() throws Exception {
        try (var unused = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             var pool = new CassandraConnectionPool(new CassandraConnectionOptions(
                     unused.getInetAddress().getHostAddress(), unused.getLocalPort(), "datacenter1"))) {
            assertTrue(EmbeddedDataSourceTest.<NoSQLProvider<?>>await(DataSourceProviderBuilder.noSqlProvider()
                    .setConnectionType(ConnectionType.Cassandra).setNoSQLConnectionPool(pool)::build).failed());
            pool.closeAsync().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

    private static String optionsDc() {
        String dc = required("APPROOK_IT_CASSANDRA_DC");
        if (!dc.matches("[a-zA-Z0-9_-]+")) throw new IllegalArgumentException("Use an alphanumeric test data center name");
        return dc;
    }

    private static void statement(SQLProvider provider, String sql) throws Exception {
        statement(provider, sql, null);
    }

    private static void statement(SQLProvider provider, String sql, QueryParameter parameters) throws Exception {
        EmbeddedDataSourceTest.<SQLOperationResult>success(handler -> provider.executeStatement(sql, parameters, handler));
    }

    private static List<Integer> clickHousePage(SQLProvider provider, String table, long offset) throws Exception {
        QueryResult page = success(handler -> provider.executeQuery(
                "SELECT id FROM " + table + " WHERE id >= ? ORDER BY id", offset, 2, QueryParameter.of(1), handler));
        return page.toJsonArray().stream().map(row -> row.getInteger("id")).toList();
    }

    private static String objectName() {
        return "approok_it_" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String required(String variable) {
        String value = System.getenv(variable);
        if (value == null || value.isBlank()) throw new IllegalStateException("Set " + variable);
        return value;
    }
}
