package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.sqlite.SQLiteErrorCode;
import org.sqlite.SQLiteException;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLOperationResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.SQLTransaction;
import com.approok.provider.core.sql.SQLUpdateResult;
import com.approok.provider.core.sql.TransactionOutcome;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.sqlite.SQLiteConnectionOptions;
import com.approok.provider.sqlite.SQLiteConnectionPool;
import com.approok.provider.sqlite.SQLiteProvider;
import provider.test.SQLiteExample;

@Timeout(20)
class SQLiteProviderTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void builderCommitsRollsBackAndReopensTheExactFile(boolean preInitialize) throws Exception {
        Path file = directory.resolve("notes # % \u00fc.db");
        try (var pool = pool(file, 5000, preInitialize)) {
            SQLProvider provider = build(pool);
            assertEquals(preInitialize ? 1 : 0, pool.getAvailableConnections().size());
            SQLiteProviderTest.<SQLOperationResult>success(handler -> provider.executeStatement(
                    "create table notes (id integer primary key, value text)", null, handler));

            SQLUpdateResult committed = success(handler -> provider.withTransaction((transaction, completion) ->
                    transaction.executeUpdate("insert into notes values (?, ?)", QueryParameter.of(1, "kept"), outcome -> {
                        if (outcome.succeeded()) completion.tryComplete(outcome.result());
                        else completion.tryFail(outcome.cause());
                    }), handler));
            assertEquals(1, committed.getAffectedRowCount());

            SQLTransaction transaction = success(provider::beginTransaction);
            try {
                SQLiteProviderTest.<SQLUpdateResult>success(handler -> transaction.executeUpdate(
                        "insert into notes values (?, ?)", QueryParameter.of(2, "discarded"), handler));
                assertEquals(TransactionOutcome.ROLLED_BACK, success(transaction::rollback));
            } finally {
                success(transaction::closeAsync);
            }
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertEquals(1, pool.getAvailableConnections().size());
        }
        assertTrue(Files.isRegularFile(file));
        Path moved = Files.move(file, directory.resolve("reopened.db"));
        try (var pool = pool(moved, 5000, false)) {
            SQLProvider reopened = build(pool);
            QueryResult rows = success(handler -> reopened.executeQuery("select value from notes order by id", handler));
            assertEquals(List.of("kept"), rows.toJsonArray().stream().map(row -> row.getString("value")).toList());
        }
    }

    @Test
    void replacementReopensTheSameFileWithTheConfiguredConnectionSettings() throws Exception {
        Path file = directory.resolve("renewal # %.db");
        var options = new SQLiteConnectionOptions().setDatabase(file.toString()).setBusyTimeoutMillis(321);
        var properties = new Properties();
        properties.setProperty("busy_timeout", "5000");
        options.setConfigurationProperties(properties);
        try (var pool = new SQLiteConnectionPool(null, options, 1, true)) {
            SQLProvider provider = build(pool);
            SQLiteProviderTest.<SQLOperationResult>success(handler -> provider.executeStatement(
                    "CREATE TABLE notes AS SELECT 7 AS id", null, handler));
            assertTrue(Files.isRegularFile(file));
            pool.discardConnection(success(pool::getConnection));
            assertTrue(pool.getAvailableConnections().isEmpty());

            assertEquals(List.of(7), ids(success(handler -> provider.executeQuery("SELECT id FROM notes", handler))));
            QueryResult timeout = success(handler -> provider.executeQuery("PRAGMA busy_timeout", handler));
            assertEquals(321, timeout.toJsonArray().getFirst().getInteger("timeout"));
            QueryResult keys = success(handler -> provider.executeQuery("PRAGMA foreign_keys", handler));
            assertEquals(1, keys.toJsonArray().getFirst().getInteger("foreign_keys"));
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertEquals(1, pool.getAvailableConnections().size());
        }
    }

    @Test
    void competingWriterReportsBusyAndCanWriteAfterTheLockIsReleased() throws Exception {
        Path file = directory.resolve("concurrent.db");
        try (var first = pool(file, 5000, true); var second = pool(file, 200, false)) {
            SQLProvider leader = build(first);
            SQLProvider contender = build(second);
            SQLiteProviderTest.<SQLOperationResult>success(handler -> leader.executeStatement(
                    "create table counter (value integer)", null, handler));
            SQLiteProviderTest.<SQLOperationResult>success(handler -> leader.executeStatement(
                    "insert into counter values (0)", null, handler));
            QueryResult timeout = success(handler -> contender.executeQuery("PRAGMA busy_timeout", handler));
            assertEquals(200, timeout.toJsonArray().getFirst().getInteger("timeout"));

            SQLTransaction transaction = success(leader::beginTransaction);
            String update = "update counter set value = value + 1";
            try {
                SQLiteProviderTest.<SQLUpdateResult>success(handler -> transaction.executeUpdate(update, null, handler));
                var refused = SQLiteProviderTest.<SQLOperationResult>await(handler ->
                        contender.executeStatement(update, null, handler));
                assertTrue(refused.failed());
                assertTrue(hasBusyCause(refused.cause()), () -> String.valueOf(refused.cause()));
                assertEquals(TransactionOutcome.COMMITTED, success(transaction::commit));
            } finally {
                success(transaction::closeAsync);
            }
            SQLOperationResult recovered = success(handler -> contender.executeStatement(update, null, handler));
            assertEquals(1, recovered.getAffectedRowCount());
            QueryResult counter = success(handler -> contender.executeQuery("select value from counter", handler));
            assertEquals(2, counter.toJsonArray().getFirst().getInteger("value"));
            assertEquals(0, first.getAllocatedConnectionCount());
            assertEquals(0, second.getAllocatedConnectionCount());
        }
    }

    @Test
    void exposesOrderedPagesAndEnablesForeignKeys() throws Exception {
        try (var pool = pool(directory.resolve("pages.db"), 5000, false)) {
            SQLProvider provider = build(pool);
            QueryResult foreignKeys = success(handler -> provider.executeQuery("PRAGMA foreign_keys", handler));
            assertEquals(1, foreignKeys.toJsonArray().getFirst().getInteger("foreign_keys"));

            String query = "with items(id) as (values (4), (1), (3), (2), (5)) select id from items where id > ? order by id";
            var parameters = QueryParameter.of(0);
            assertEquals(List.of(1, 2), ids(success(handler -> provider.executeQuery(query, 2, parameters, handler))));
            assertEquals(List.of(3, 4), ids(success(handler -> provider.executeQuery(query, 2, 2, parameters, handler))));
            assertEquals(List.of(5), ids(success(handler -> provider.executeQuery(query, 4, 2, parameters, handler))));
        }
    }

    @Test
    void closedPoolRejectsAcquisitionAndUnconfiguredBuilderReportsFailure() throws Exception {
        try (var unconfigured = new SQLiteConnectionPool(null, new SQLiteConnectionOptions(), 1, true)) {
            var missingFile = await(builder(unconfigured)::build);
            assertTrue(missingFile.failed());
            assertInstanceOf(IllegalArgumentException.class, missingFile.cause());
        }
        try (var pool = pool(directory.resolve("closed.db"), 5000, true)) {
            build(pool);
            Connection lease = success(pool::getConnection);
            try (lease) {
                pool.close();
                assertTrue(SQLiteProviderTest.<Connection>await(pool::getConnection).failed());
            }
            assertTrue(lease.isClosed());
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertTrue(pool.getAvailableConnections().isEmpty());
        }
    }

    @Test
    void runnableExampleKeepsNotesAcrossInvocations() throws Exception {
        Path file = directory.resolve("example.db");
        SQLiteExample.main(new String[]{file.toString()});
        SQLiteExample.main(new String[]{file.toString()});
        try (var pool = pool(file, 5000, false)) {
            SQLProvider provider = build(pool);
            QueryResult notes = success(handler -> provider.executeQuery(
                    "select note from approok_example_notes order by id", handler));
            assertEquals(List.of("Hello from AppRook", "Hello from AppRook"),
                    notes.toJsonArray().stream().map(row -> row.getString("note")).toList());
        }
    }

    private static SQLiteConnectionPool pool(Path file, int busyTimeoutMillis, boolean preInitialize) {
        return new SQLiteConnectionPool(null, new SQLiteConnectionOptions()
                .setDatabase(file.toString()).setBusyTimeoutMillis(busyTimeoutMillis), 1, preInitialize);
    }

    private static SQLProviderBuilder builder(SQLiteConnectionPool pool) {
        return DataSourceProviderBuilder.sqlProvider().setConnectionType(ConnectionType.SQLite).setSqlConnectionPool(pool);
    }

    private static SQLProvider build(SQLiteConnectionPool pool) throws Exception {
        SQLProvider provider = success(builder(pool)::build);
        assertInstanceOf(SQLiteProvider.class, provider);
        assertSame(pool, provider.getConnectionPool());
        return provider;
    }

    private static boolean hasBusyCause(Throwable cause) {
        for (var error = cause; error != null; error = error.getCause()) {
            if (error instanceof SQLiteException sqlite && sqlite.getResultCode() == SQLiteErrorCode.SQLITE_BUSY) return true;
        }
        return false;
    }

    private static List<Integer> ids(QueryResult result) {
        return result.toJsonArray().stream().map(row -> row.getInteger("id")).toList();
    }

    private static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var completed = new CompletableFuture<AsyncResult<T>>();
        operation.accept(completed::complete);
        return completed.get(6, TimeUnit.SECONDS);
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var completed = await(operation);
        assertTrue(completed.succeeded(), () -> String.valueOf(completed.cause()));
        return completed.result();
    }
}
