package com.approok.provider;

import static org.junit.jupiter.api.Assertions.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import javax.sql.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.*;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.provider.oracle.*;
import oracle.jdbc.datasource.impl.OracleConnectionPoolDataSource;
import oracle.jdbc.datasource.impl.OracleDataSource;

/** Checks all adapter entrypoints against H2 and Oracle resource ownership without a server. */
class SQLAdapterTransactionTest {
    @ParameterizedTest
    @EnumSource(value = ConnectionType.class, names = {"MySQL", "PostgreSQL", "MsSQL", "Oracle", "YugaByteDB"})
    void builderAndEveryAdapterUseTheSharedTransactionLifecycle(ConnectionType type) throws Exception {
        String databaseUrl = "jdbc:h2:mem:" + UUID.randomUUID();
        SQLConnectionOptions options = new SQLConnectionOptions() {
            @Override public void buildURL() { setConnectionURL(databaseUrl); }
        };
        try (SQLConnectionPool pool = new SQLConnectionPool(null, options, 1, true) {
            @Override public Connection createConnection() throws SQLException { return DriverManager.getConnection(databaseUrl); }
        }) {
            TransactionOptions defaults = new TransactionOptions().setTimeoutMillis(5_000);
            SQLProvider provider = success(h -> new SQLProviderBuilder().setConnectionType(type).setSqlConnectionPool(pool)
                    .withDefaultColumnLetterCase(LetterCaseType.LOWER).withTransactionOptions(defaults).build(h));
            defaults.setTimeoutMillis(1); assertEquals(5_000, provider.getTransactionOptions().getTimeoutMillis());
            assertEquals(1, pool.getAvailableConnections().size()); assertEquals(0, pool.getAllocatedConnectionCount());
            SQLAdapterTransactionTest.<SQLOperationResult>success(h -> provider.executeStatement("create table steps(id int primary key)", null, h));
            Integer result = success(h -> provider.withTransaction((tx, done) -> tx.executeUpdate("insert into steps values(?)",
                    QueryParameter.create().addInt(7), inserted -> {
                        if (inserted.failed()) { done.tryFail(inserted.cause()); return; }
                        tx.executeQuery("select id from steps", selected -> {
                            if (selected.failed()) done.tryFail(selected.cause());
                            else done.tryComplete(selected.result().toJsonArray().getFirst().getInteger("id"));
                        });
                    }), h));
            assertEquals(7, result); assertEquals(0, pool.getAllocatedConnectionCount());
            AsyncResult<Object> failed = await(h -> provider.withTransaction((tx, done) -> tx.executeUpdate(
                    "insert into steps values(8)", null, inserted -> done.tryFail("Business rollback")), h));
            assertTrue(failed.failed()); assertEquals(TransactionOutcome.ROLLED_BACK, ((SQLTransactionException) failed.cause()).getOutcome());
            QueryResult rows = success(h -> provider.executeQuery("select count(*) as total from steps", h));
            assertEquals(1L, rows.toJsonArray().getFirst().getLong("total"));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void oracleBothModesRespectCapacityAndClosePhysicalOwners(boolean pooled) throws Exception {
        OracleConnectionOptions options = new OracleConnectionOptions(); options.setUseOraclePooledConnection(pooled);
        options.setUser("sa"); options.setPassword(""); options.setConnectionURL("jdbc:oracle:thin:@//localhost:1521/test");
        AtomicInteger opened = new AtomicInteger(), ownerClosed = new AtomicInteger();
        String databaseUrl = "jdbc:h2:mem:" + UUID.randomUUID();
        OracleConnectionPool pool = new OracleConnectionPool(null, options, 1, false) {
            @Override protected OracleDataSource createDataSource(boolean usePooled) throws SQLException {
                if (!usePooled) return new OracleDataSource() {
                    @Override public Connection getConnection() throws SQLException { opened.incrementAndGet(); return DriverManager.getConnection(databaseUrl); }
                };
                return new OracleConnectionPoolDataSource() {
                    @Override public PooledConnection getPooledConnection() throws SQLException {
                        opened.incrementAndGet(); Connection physical = DriverManager.getConnection(databaseUrl);
                        return new PooledConnection() {
                            @Override public Connection getConnection() { return physical; }
                            @Override public void close() throws SQLException { ownerClosed.incrementAndGet(); physical.close(); }
                            @Override public void addConnectionEventListener(ConnectionEventListener listener) { }
                            @Override public void removeConnectionEventListener(ConnectionEventListener listener) { }
                            @Override public void addStatementEventListener(StatementEventListener listener) { }
                            @Override public void removeStatementEventListener(StatementEventListener listener) { }
                        };
                    }
                };
            }
            @Override public boolean isUsable(Connection connection) { return true; }
        };
        Connection physical;
        try (pool) {
            Connection first = success(pool::getConnection); physical = first.unwrap(Connection.class);
            assertTrue(SQLAdapterTransactionTest.<Connection>await(pool::getConnection).failed()); assertEquals(1, opened.get());
            pool.releaseConnection(first);
            Connection second = success(h -> pool.getConnection(false, h)); assertNotSame(first, second);
            assertSame(physical, second.unwrap(Connection.class)); second.rollback(); pool.releaseConnection(second);
            assertEquals(1, pool.getAvailableConnections().size()); assertEquals(1, opened.get()); assertEquals(0, ownerClosed.get());
        }
        assertTrue(physical.isClosed()); assertEquals(pooled ? 1 : 0, ownerClosed.get());
    }

    /** Waits for an asynchronous adapter result with a bounded deadline. */
    static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        CompletableFuture<AsyncResult<T>> result = new CompletableFuture<>(); start.accept(result::complete); return result.get(5, TimeUnit.SECONDS);
    }
    /** Asserts an adapter operation succeeded and returns its value. */
    static <T> T success(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        AsyncResult<T> result = await(start); assertTrue(result.succeeded(), () -> String.valueOf(result.cause())); return result.result();
    }
}
