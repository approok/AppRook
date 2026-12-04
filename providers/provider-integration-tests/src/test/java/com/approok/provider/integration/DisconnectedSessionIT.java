package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.*;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.*;
import com.approok.provider.mssql.MsSQLConnectionPool;
import com.approok.provider.yugabytedb.YgSQLConnectionPool;

/**
 * Verifies that the pool replaces an idle session terminated by the fixture and can
 * continue an operation with a new session.
 */
class DisconnectedSessionIT {

    /** Creates a disconnected session it with default field values. */
    DisconnectedSessionIT() {
    }
    /** {@return the scenarios} */
    static Stream<Arguments> scenarios() {
        return Stream.of(SqlDatabase.MSSQL, SqlDatabase.YUGABYTEDB)
                .flatMap(engine -> Stream.of(false, true).map(inject -> Arguments.of(engine, inject)));
    }

    /**
     * Checks that a request uses a replacement session after the current session disconnects.
     *
     * @param engine configured backend scenario
     * @param inject whether to inject a connection failure
     * @throws Exception the operation reports an error
     */
    @ParameterizedTest(name = "{0} replaces a terminated session, inject close failure = {1}")
    @MethodSource("scenarios")
    void sameRequestUsesNewSession(SqlDatabase engine, boolean inject) throws Exception {
        boolean mssql = engine == SqlDatabase.MSSQL;
        String tag = "wilabs_" + UUID.randomUUID().toString().replace("-", "");
        String counter = "wilabs." + tag;
        String identitySql = mssql
                ? "select cast(connection_id as varchar(36)) from sys.dm_exec_requests where session_id=@@spid"
                : "select pg_backend_pid()::text";
        try (SqlDatabase.RunningDatabase db = engine.start(); Connection observer = db.connect()) {
            var meta = observer.getMetaData();
            assertEquals(engine.product, meta.getDatabaseProductName());
            if (!mssql) assertTrue(scalar(observer, "select version()").contains("-YB-"));
            System.out.printf("ENGINE=%s CATALOG=%s DRIVER=%s %s SERVER=%s%n", engine, observer.getCatalog(),
                    meta.getDriverName(), meta.getDriverVersion(), meta.getDatabaseProductVersion());
            SQLProvider provider = db.provider(false);
            SQLException injected = new SQLException("Injected after successful native JDBC close", "08006");
            AtomicBoolean armCloseFailure = new AtomicBoolean();
            if (inject) {
                try (SQLConnectionPool originalPool = (SQLConnectionPool) provider.getConnectionPool()) {
                    SQLConnectionOptions options = originalPool.getSqlConnectionOptions();
                    SQLConnectionPool instrumented = mssql ? new MsSQLConnectionPool(null, options, 1, false) {
                        @Override protected void closePhysicalConnection(Connection connection) throws SQLException {
                            super.closePhysicalConnection(connection);
                            if (armCloseFailure.getAndSet(false)) throw injected;
                        }
                    } : new YgSQLConnectionPool(null, options, 1, false) {
                        @Override protected void closePhysicalConnection(Connection connection) throws SQLException {
                            super.closePhysicalConnection(connection);
                            if (armCloseFailure.getAndSet(false)) throw injected;
                        }
                    };
                    provider.setConnectionPool(instrumented);
                }
            }
            try (SQLConnectionPool pool = (SQLConnectionPool) provider.getConnectionPool()) {
                Connection initial = success(pool::getConnection);
                String original;
                int id;
                try (Statement statement = initial.createStatement()) {
                    assertEquals(observer.getCatalog(), initial.getCatalog());
                    assertEquals(scalar(observer, mssql ? "select original_login()" : "select current_user"),
                            scalar(initial, mssql ? "select original_login()" : "select current_user"));
                    statement.execute(mssql ? "declare @tag varbinary(128)=cast('" + tag
                            + "' as varbinary(128)); set context_info @tag" : "set application_name='" + tag + "'");
                    original = scalar(initial, identitySql);
                    id = Integer.parseInt(scalar(initial, mssql ? "select @@spid" : "select pg_backend_pid()"));
                } finally { pool.releaseConnection(initial); }
                assertEquals(1, pool.getAvailableConnections().size());
                assertNotEquals(id, Integer.parseInt(scalar(observer, mssql ? "select @@spid" : "select pg_backend_pid()")));

                if (mssql) {
                    String guard = "select count(*) from sys.dm_exec_sessions s join sys.dm_exec_connections c "
                            + "on c.session_id=s.session_id where s.session_id=" + id
                            + " and s.original_login_name=original_login() and s.database_id=db_id() "
                            + "and s.context_info=cast('" + tag + "' as varbinary(128)) and c.connection_id='"
                            + UUID.fromString(original) + "' and s.status='sleeping'";
                    try (Statement control = observer.createStatement()) {
                        control.execute("if (" + guard + ")=1 begin kill " + id
                                + " end else throw 50000, 'Test session identity mismatch', 1");
                    }
                } else {
                    assertEquals("true", scalar(observer, "select pg_terminate_backend(pid)::text from pg_stat_activity "
                            + "where pid=" + id + " and application_name='" + tag + "' and usename=current_user "
                            + "and datname=current_database() and state='idle'"));
                }

                armCloseFailure.set(inject);
                CompletableFuture<Throwable> cleanup = new CompletableFuture<>();
                pool.setCheckoutLifecycle(() -> new SQLConnectionPool.CheckoutLifecycle() {
                    @Override public void inScope(Runnable callback) { callback.run(); }
                    @Override public void completed(Throwable failure) { cleanup.complete(failure); }
                });
                String countSql = mssql ? "select cast(session_context(N'" + counter + "') as int)"
                        : "select current_setting('" + counter + "')";
                String query = mssql
                        ? "set nocount on; declare @n int=coalesce(cast(session_context(N'" + counter
                          + "') as int),0)+1; exec sys.sp_set_session_context @key=N'" + counter
                          + "',@value=@n; select (" + identitySql + ") as sid, @n as n"
                        : "select pg_backend_pid()::text as sid, set_config('" + counter
                          + "',(coalesce(nullif(current_setting('" + counter
                          + "',true),''),'0')::int+1)::text,false)::int as n";
                QueryResult result = success(h -> provider.executeQuery(query, h));
                Throwable closeFailure = cleanup.get(15, TimeUnit.SECONDS);
                pool.setCheckoutLifecycle(null);
                if (inject) {
                    assertFalse(armCloseFailure.get(), "The invalid connection must have reached native close");
                    assertSame(injected, closeFailure);
                }
                var rows = result.toJsonArray();
                assertEquals(1, rows.size());
                String replacement = rows.getFirst().getString("sid");
                assertNotNull(replacement);
                assertNotEquals(original, replacement);
                assertEquals(1, rows.getFirst().getInteger("n"));
                Connection verify = success(pool::getConnection);
                try {
                    assertEquals(replacement, scalar(verify, identitySql));
                    assertEquals("1", scalar(verify, countSql));
                } finally { pool.releaseConnection(verify); }
                assertEquals(0, pool.getAllocatedConnectionCount());
                assertEquals(1, pool.getAvailableConnections().size());
                System.out.printf("RECOVERY engine=%s inject=%s original=%s replacement=%s executions=1 cleanup=%s%n",
                        engine, inject, original, replacement, closeFailure instanceof SQLException error
                                ? "SQLState=" + error.getSQLState() + " code=" + error.getErrorCode() : closeFailure);
            }
        }
    }

    private static String scalar(Connection c, String query) throws SQLException {
        try (Statement statement = c.createStatement(); ResultSet row = statement.executeQuery(query)) {
            assertTrue(row.next(), "Expected one row");
            String value = row.getString(1);
            assertFalse(row.next(), "Expected a unique test session");
            return value;
        }
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        CompletableFuture<AsyncResult<T>> response = new CompletableFuture<>();
        start.accept(response::complete);
        AsyncResult<T> result = response.get(20, TimeUnit.SECONDS);
        if (result.failed()) throw new AssertionError("Provider operation failed", result.cause());
        return result.result();
    }
}
