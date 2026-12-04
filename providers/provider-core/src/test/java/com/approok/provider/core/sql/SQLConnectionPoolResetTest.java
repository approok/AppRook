package com.approok.provider.core.sql;

import static org.junit.jupiter.api.Assertions.*;

import java.lang.reflect.*;
import java.sql.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import com.approok.core.async.AsyncResult;

/** Counts JDBC calls and injects faults without opening a socket or running a benchmark. */
class SQLConnectionPoolResetTest {
    private static final Map<String, Object> DEFAULTS = Map.of(
            "ReadOnly", false, "TransactionIsolation", Connection.TRANSACTION_READ_COMMITTED,
            "Catalog", "database", "Schema", "public", "Holdability", ResultSet.CLOSE_CURSORS_AT_COMMIT,
            "NetworkTimeout", 0);

    @Test void repeatedQueriesSkipUnchangedStateReadsAndKeepValidationMetadataAndCleanup() throws Exception {
        try (Pool pool = new Pool()) {
            pool.initConnections();
            Jdbc jdbc = pool.created.getFirst(); jdbc.resetCounts();
            SQLProvider provider = provider(pool);
            for (int i = 0; i < 2; i++) {
                AtomicInteger callbacks = new AtomicInteger();
                CompletableFuture<AsyncResult<QueryResult>> reply = new CompletableFuture<>();
                provider.executeQuery("select id as value from items", result -> {
                    callbacks.incrementAndGet(); jdbc.events.add("callback"); reply.complete(result);
                });
                AsyncResult<QueryResult> result = reply.get(5, TimeUnit.SECONDS);
                assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
                assertEquals(1, callbacks.get());
                assertEquals(7, result.result().toJsonArray().getFirst().getInteger("value"));
                assertEquals("items", result.result().getFields()[0].getTableName());
                assertEquals("public", result.result().getFields()[0].getTableSchema());
                assertNull(result.result().getResultSet());
            }
            assertEquals(1, pool.created.size());
            for (String property : DEFAULTS.keySet()) assertEquals(0, jdbc.count(getter(property)), property);
            assertEquals(2, jdbc.count("isValid")); assertEquals(2, pool.healthChecks);
            assertEquals(5, jdbc.validationTimeout);
            assertEquals(2, jdbc.count("clearWarnings"));
            assertEquals(2, jdbc.count("rows.close")); assertEquals(2, jdbc.count("statement.close"));
            assertEquals(0, jdbc.count("commit")); assertEquals(0, jdbc.count("rollback"));
            assertEquals(0, pool.getAllocatedConnectionCount()); assertEquals(1, pool.getAvailableConnections().size());
            assertOrder(jdbc.events, "executeQuery", "metadata", "rows.next", "rows.close", "statement.close", "clearWarnings", "callback");
        }
    }

    @ParameterizedTest @ValueSource(strings = {"ReadOnly", "TransactionIsolation", "Catalog", "Schema", "Holdability", "NetworkTimeout"})
    void changedJdbcPropertyTriggersFullSessionReset(String property) throws Exception {
        try (Pool pool = new Pool()) {
            Connection lease = borrow(pool, false); Jdbc jdbc = pool.created.getFirst(); jdbc.resetCounts();
            set(lease, property, changed(property));
            pool.finishConnection(lease, false, false);
            assertEquals(DEFAULTS, jdbc.state);
            for (String name : DEFAULTS.keySet()) assertEquals(1, jdbc.count(getter(name)), name);
            assertEquals(2, jdbc.count("set" + property)); // Caller change and pool restore.
            assertEquals(1, jdbc.count("rollback")); assertTrue(jdbc.autoCommit);
            assertOrder(jdbc.events, "rollback", getter(property), "clearWarnings", "setAutoCommit");
            Connection next = borrow(pool, true); jdbc.resetCounts(); pool.finishConnection(next, false, false);
            for (String name : DEFAULTS.keySet()) assertEquals(0, jdbc.count(getter(name)), name);
        }
    }

    @Test void setterSideEffectsOnAnotherSessionPropertyAreAlsoRestored() throws Exception {
        try (Pool pool = new Pool()) {
            Connection lease = borrow(pool, true); Jdbc jdbc = pool.created.getFirst();
            jdbc.catalogChangesSchema = true;
            lease.setCatalog("changed");
            assertEquals("catalog_schema", jdbc.state.get("Schema"));
            pool.finishConnection(lease, false, false);
            assertEquals(DEFAULTS, jdbc.state);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"ReadOnly", "TransactionIsolation", "Catalog", "Schema", "Holdability", "NetworkTimeout"})
    void setterThatChangesStateThenThrowsStillRequiresReset(String property) throws Exception {
        try (Pool pool = new Pool()) {
            Connection lease = borrow(pool, true); Jdbc jdbc = pool.created.getFirst(); jdbc.resetCounts();
            SQLException original = new SQLException("setter failed after mutation", "HY000");
            jdbc.failOnce = "set" + property; jdbc.failure = original;
            assertSame(original, assertThrows(SQLException.class, () -> set(lease, property, changed(property))));
            pool.finishConnection(lease, false, false);
            assertEquals(DEFAULTS, jdbc.state); assertFalse(jdbc.closed);
            assertEquals(1, jdbc.count(getter(property))); assertEquals(2, jdbc.count("set" + property));
        }
    }

    @ParameterizedTest @ValueSource(strings = {"connection", "statement", "prepared", "rows", "metadata", "metadataRows", "array"})
    void escapedDriverObjectsKeepFullResetEvenOnLaterLeases(String kind) throws Exception {
        try (Pool pool = new Pool()) {
            Connection lease = borrow(pool, true); Jdbc jdbc = pool.created.getFirst();
            Connection escaped = switch (kind) {
                case "connection" -> lease.unwrap(Connection.class);
                case "statement" -> lease.createStatement().unwrap(Statement.class).getConnection();
                case "prepared" -> lease.prepareStatement("select 1").unwrap(PreparedStatement.class).getConnection();
                case "rows" -> lease.createStatement().executeQuery("select 1").unwrap(DriverAccess.class).connection();
                case "metadata" -> lease.getMetaData().unwrap(DatabaseMetaData.class).getConnection();
                case "metadataRows" -> lease.getMetaData().getTables(null, null, null, null).getStatement().getConnection();
                case "array" -> lease.createArrayOf("int4", new Object[]{1}).getResultSet().getStatement().getConnection();
                default -> throw new AssertionError(kind);
            };
            assertSame(jdbc.connection, escaped);
            escaped.setSchema("changed"); escaped.setTransactionIsolation(Connection.TRANSACTION_SERIALIZABLE);
            jdbc.resetCounts(); pool.finishConnection(lease, false, false);
            assertEquals(DEFAULTS, jdbc.state);
            for (String name : DEFAULTS.keySet()) assertEquals(1, jdbc.count(getter(name)), name);
            Connection next = borrow(pool, true);
            // A retained driver object can bypass the next handle as well.
            escaped.setSchema("changed_again"); jdbc.resetCounts();
            pool.finishConnection(next, false, false);
            assertEquals(DEFAULTS, jdbc.state);
            for (String name : DEFAULTS.keySet()) assertEquals(1, jdbc.count(getter(name)), name);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"statement", "prepared", "callable", "failedQuery"})
    void sqlThatCanChangeSessionStateKeepsFullReset(String kind) throws Exception {
        try (Pool pool = new Pool()) {
            Connection lease = borrow(pool, true); Jdbc jdbc = pool.created.getFirst();
            jdbc.sqlChangesSchema = true;
            switch (kind) {
                case "statement" -> lease.createStatement().execute("set schema changed");
                case "prepared" -> lease.prepareStatement("set schema changed").executeLargeUpdate();
                case "callable" -> lease.prepareCall("call change_schema()").executeQuery();
                case "failedQuery" -> {
                    jdbc.queryFailure = new SQLException("query failed after mutation", "HY000");
                    assertSame(jdbc.queryFailure, assertThrows(SQLException.class, () -> lease.createStatement().executeQuery("set schema changed")));
                }
            }
            assertEquals("sql_schema", jdbc.state.get("Schema")); jdbc.resetCounts();
            pool.finishConnection(lease, false, false);
            assertEquals(DEFAULTS, jdbc.state);
            for (String name : DEFAULTS.keySet()) assertEquals(1, jdbc.count(getter(name)), name);
        }
    }

    @Test void failedResetDiscardsConnectionAndPreservesDriverCause() throws Exception {
        try (Pool pool = new Pool()) {
            Connection lease = borrow(pool, false); Jdbc jdbc = pool.created.getFirst();
            lease.setSchema("changed"); jdbc.failOnce = "setSchema";
            SQLException original = jdbc.failure = new SQLException("reset failed", "08006");
            assertSame(original, assertThrows(SQLException.class, () -> pool.finishConnection(lease, false, false)));
            assertTrue(jdbc.closed); assertEquals(1, jdbc.count("rollback"));
            assertTrue(pool.getAvailableConnections().isEmpty()); assertEquals(0, pool.getAllocatedConnectionCount());
            Connection next = borrow(pool, true); assertEquals(2, pool.created.size()); pool.releaseConnection(next);
        }
    }

    @ParameterizedTest @ValueSource(strings = {"closed", "invalid", "unusable"})
    void unhealthyIdleConnectionIsReplacedBeforeQuery(String kind) throws Exception {
        try (Pool pool = new Pool()) {
            pool.initConnections(); Jdbc old = pool.created.getFirst();
            if (kind.equals("closed")) old.closed = true;
            if (kind.equals("invalid")) old.valid = false;
            if (kind.equals("unusable")) old.usable = false;
            CompletableFuture<AsyncResult<QueryResult>> reply = new CompletableFuture<>();
            provider(pool).executeQuery("select 1", reply::complete);
            assertTrue(reply.get(5, TimeUnit.SECONDS).succeeded());
            assertEquals(2, pool.created.size()); assertTrue(old.closed);
            assertEquals(0, old.count("executeQuery")); assertEquals(1, pool.getAvailableConnections().size());
        }
    }

    @Test void closeFailureOnInvalidIdleConnectionStillAllowsQueryOnReplacement() throws Exception {
        try (Pool pool = new Pool()) {
            pool.initConnections();
            Jdbc old = pool.created.getFirst();
            old.valid = false;
            old.failOnce = "close";
            old.failure = new SQLException("ORA-01012: not logged on", "72000", 1012);

            CompletableFuture<AsyncResult<QueryResult>> reply = new CompletableFuture<>();
            provider(pool).executeQuery("select 1", reply::complete);
            AsyncResult<QueryResult> result = reply.get(5, TimeUnit.SECONDS);

            assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
            assertEquals(1, old.count("close"));
            assertEquals(0, old.count("executeQuery"));
            assertEquals(2, pool.created.size());
            assertEquals(1, pool.created.getLast().count("executeQuery"));
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertEquals(1, pool.getAvailableConnections().size());
        }
    }

    @Test void validationFailureKeepsOriginalCauseAndOneAsyncCallback() throws Exception {
        try (Pool pool = new Pool()) {
            pool.initConnections(); Jdbc jdbc = pool.created.getFirst();
            jdbc.failOnce = "isValid"; SQLException original = jdbc.failure = new SQLException("probe failed", "08006");
            AtomicInteger calls = new AtomicInteger(); CompletableFuture<AsyncResult<QueryResult>> reply = new CompletableFuture<>();
            provider(pool).executeQuery("select 1", result -> { calls.incrementAndGet(); reply.complete(result); });
            assertSame(original, reply.get(5, TimeUnit.SECONDS).cause()); assertEquals(1, calls.get());
            assertTrue(jdbc.closed); assertEquals(0, pool.getAllocatedConnectionCount()); assertTrue(pool.getAvailableConnections().isEmpty());
        }
    }

    @Test void executorQueueIsSeparateFromJdbcAndCallbackFollowsMaterializationAndCleanup() throws Exception {
        try (Pool pool = new Pool()) {
            pool.initConnections(); Jdbc jdbc = pool.created.getFirst(); jdbc.resetCounts();
            ExecutorService worker = Executors.newSingleThreadExecutor();
            CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
            try {
                worker.submit(() -> { entered.countDown(); try { release.await(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                SQLProvider provider = provider(pool); provider.setJdbcExecutor(worker);
                CompletableFuture<AsyncResult<QueryResult>> reply = new CompletableFuture<>();
                provider.executeQuery("select 1", result -> { jdbc.events.add("callback"); reply.complete(result); });
                assertFalse(reply.isDone()); assertTrue(jdbc.events.isEmpty(), "Queued acquisition has not touched JDBC");
                release.countDown(); assertTrue(reply.get(5, TimeUnit.SECONDS).succeeded());
                assertOrder(jdbc.events, "isValid", "executeQuery", "metadata", "rows.next", "rows.close", "statement.close", "clearWarnings", "callback");
            } finally { release.countDown(); worker.shutdownNow(); assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS)); }
        }
    }

    private static void assertOrder(List<String> events, String... expected) {
        int position = -1;
        for (String event : expected) {
            int found = events.subList(position + 1, events.size()).indexOf(event);
            assertTrue(found >= 0, () -> event + " missing/out of order in " + events);
            position += found + 1;
        }
    }

    private static String getter(String property) { return property.equals("ReadOnly") ? "isReadOnly" : "get" + property; }
    private static Object changed(String property) {
        return switch (property) {
            case "ReadOnly" -> true;
            case "TransactionIsolation" -> Connection.TRANSACTION_SERIALIZABLE;
            case "Catalog", "Schema" -> "changed";
            case "Holdability" -> ResultSet.HOLD_CURSORS_OVER_COMMIT;
            case "NetworkTimeout" -> 1234;
            default -> throw new AssertionError(property);
        };
    }
    private static void set(Connection c, String property, Object value) throws SQLException {
        switch (property) {
            case "ReadOnly" -> c.setReadOnly((boolean) value);
            case "TransactionIsolation" -> c.setTransactionIsolation((int) value);
            case "Catalog" -> c.setCatalog((String) value);
            case "Schema" -> c.setSchema((String) value);
            case "Holdability" -> c.setHoldability((int) value);
            case "NetworkTimeout" -> c.setNetworkTimeout(Runnable::run, (int) value);
            default -> throw new AssertionError(property);
        }
    }
    private static Connection borrow(Pool pool, boolean autoCommit) throws Exception {
        CompletableFuture<AsyncResult<Connection>> reply = new CompletableFuture<>(); pool.getConnection(autoCommit, reply::complete);
        AsyncResult<Connection> result = reply.get(5, TimeUnit.SECONDS);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause())); return result.result();
    }
    private static SQLProvider provider(Pool pool) {
        SQLProvider provider = new SQLProvider() {
            @Override public String generateLimittedQuery(String sql, long limit) { throw new AssertionError(); }
            @Override public String generateSeekQuery(String sql, long offset, long limit) { throw new AssertionError(); }
        };
        provider.setConnectionPool(pool); return provider;
    }
    private static final class Pool extends SQLConnectionPool {
        final List<Jdbc> created = new CopyOnWriteArrayList<>();
        int healthChecks;
        Pool() { super(null); setPoolSize(1); }
        @Override public Connection createConnection() { Jdbc jdbc = new Jdbc(); created.add(jdbc); return jdbc.connection; }
        @Override public boolean isUsable(Connection connection) { healthChecks++; return created.stream().filter(j -> j.connection == connection).findFirst().orElseThrow().usable; }
    }
    private interface DriverAccess { Connection connection(); }
    private static final class Jdbc implements InvocationHandler {
        final Map<String, Object> state = new HashMap<>(DEFAULTS);
        final Map<String, Integer> counts = new ConcurrentHashMap<>();
        final List<String> events = new CopyOnWriteArrayList<>();
        final Connection connection = proxy(Connection.class, this);
        boolean autoCommit = true, closed, valid = true, usable = true, catalogChangesSchema, sqlChangesSchema;
        String failOnce;
        SQLException failure;
        SQLException queryFailure;
        int validationTimeout;
        void resetCounts() { counts.clear(); events.clear(); }
        int count(String name) { return counts.getOrDefault(name, 0); }
        void record(String name) { counts.merge(name, 1, Integer::sum); events.add(name); }
        @Override public Object invoke(Object object, Method method, Object[] args) throws SQLException {
            String name = method.getName(); record(name);
            if (name.startsWith("set") && state.containsKey(name.substring(3))) state.put(name.substring(3), args[args.length - 1]);
            if (name.equals("setCatalog") && catalogChangesSchema) state.put("Schema", "catalog_schema");
            if (name.equals(failOnce)) { failOnce = null; throw failure; }
            if (name.equals("isReadOnly")) return state.get("ReadOnly");
            if (name.startsWith("get") && state.containsKey(name.substring(3))) return state.get(name.substring(3));
            if (name.startsWith("set") && state.containsKey(name.substring(3))) return null;
            return switch (name) {
                case "hashCode" -> System.identityHashCode(object);
                case "equals" -> object == args[0];
                case "toString" -> "OfflineStateConnection";
                case "isClosed" -> closed;
                case "isValid" -> { validationTimeout = (int) args[0]; yield valid; }
                case "getAutoCommit" -> autoCommit;
                case "setAutoCommit" -> { autoCommit = (boolean) args[0]; yield null; }
                case "clearWarnings", "commit", "rollback" -> null;
                case "close" -> { closed = true; yield null; }
                case "createStatement" -> statement(false);
                case "prepareStatement" -> statement(true);
                case "prepareCall" -> statement(CallableStatement.class);
                case "createArrayOf" -> proxy(java.sql.Array.class, (p, m, a) -> switch (m.getName()) {
                    case "getResultSet" -> rows(statement(false));
                    case "free" -> { record("array.free"); yield null; }
                    default -> throw new AssertionError(m);
                });
                case "getMetaData" -> proxy(DatabaseMetaData.class, (p, m, a) -> switch (m.getName()) {
                    case "getConnection" -> connection;
                    case "getTables" -> rows(statement(false));
                    case "unwrap" -> p;
                    default -> throw new AssertionError(m);
                });
                default -> throw new AssertionError(method);
            };
        }
        Statement statement(boolean prepared) {
            return statement(prepared ? PreparedStatement.class : Statement.class);
        }
        Statement statement(Class<? extends Statement> type) {
            return proxy(type, (p, m, a) -> switch (m.getName()) {
                case "getConnection" -> connection;
                case "unwrap" -> a[0] == DriverAccess.class ? (DriverAccess) () -> connection : p;
                case "close" -> { record("statement.close"); yield null; }
                case "execute", "executeLargeUpdate" -> {
                    if (sqlChangesSchema) state.put("Schema", "sql_schema");
                    yield m.getName().equals("execute") ? Boolean.FALSE : (Object) Long.valueOf(1);
                }
                case "executeQuery" -> {
                    record("executeQuery");
                    if (sqlChangesSchema) state.put("Schema", "sql_schema");
                    if (queryFailure != null) throw queryFailure;
                    yield rows((Statement) p);
                }
                default -> throw new AssertionError(m);
            });
        }
        ResultSet rows(Statement parent) {
            ResultSetMetaData metadata = proxy(ResultSetMetaData.class, (p, m, a) -> switch (m.getName()) {
                case "getColumnCount" -> 1;
                case "getColumnName" -> "id";
                case "getColumnLabel" -> "value";
                case "getColumnType" -> Types.INTEGER;
                case "getColumnTypeName" -> "int4";
                case "getColumnClassName" -> Integer.class.getName();
                case "getColumnDisplaySize", "getPrecision" -> 10;
                case "getScale" -> 0;
                case "getCatalogName" -> "database";
                case "getSchemaName" -> "public";
                case "getTableName" -> "items";
                default -> throw new AssertionError(m);
            });
            AtomicInteger position = new AtomicInteger();
            return proxy(ResultSet.class, (p, m, a) -> switch (m.getName()) {
                case "getMetaData" -> { record("metadata"); yield metadata; }
                case "getStatement" -> parent;
                case "unwrap" -> a[0] == DriverAccess.class ? (DriverAccess) () -> connection : p;
                case "next" -> { record("rows.next"); yield position.getAndIncrement() == 0; }
                case "getObject" -> 7;
                case "close" -> { record("rows.close"); yield null; }
                default -> throw new AssertionError(m);
            });
        }
    }
    @SuppressWarnings("unchecked") private static <T> T proxy(Class<? extends T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler);
    }
}
