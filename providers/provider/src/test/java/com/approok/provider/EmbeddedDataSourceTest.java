package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.QueryParameter;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLConnectionPool;
import com.approok.provider.core.sql.SQLOperationResult;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.SQLTransaction;
import com.approok.provider.core.sql.SQLUpdateResult;
import com.approok.provider.core.sql.TransactionOutcome;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.duckdb.DuckDbConnectionOptions;
import com.approok.provider.duckdb.DuckDbConnectionPool;
import com.approok.provider.h2.H2ConnectionOptions;
import com.approok.provider.h2.H2ConnectionPool;

@Timeout(35)
class EmbeddedDataSourceTest {
    @TempDir
    Path directory;

    @ParameterizedTest
    @EnumSource(value = ConnectionType.class, names = {"DuckDB", "H2"})
    void filePersistsAndBothPhysicalConnectionsShareTransactions(ConnectionType type) throws Exception {
        String path = directory.resolve("events # ü").toAbsolutePath().toString().replace('\\', '/');
        try (SQLConnectionPool pool = filePool(type, path, true)) {
            SQLProvider provider = build(type, pool);
            assertEquals(2, pool.getAvailableConnections().size());
            EmbeddedDataSourceTest.<SQLOperationResult>success(handler -> provider.executeStatement(
                    "CREATE TABLE events(id INTEGER PRIMARY KEY, note VARCHAR(60))", null, handler));
            assertEquals(1, write(provider, "events", 2, "committed", true));
            write(provider, "events", 3, "aborted", false);
            assertEquals(List.of(2), page(provider, 0, 5));
            assertEquals(0, pool.getAllocatedConnectionCount());
        }
        try (SQLConnectionPool pool = filePool(type, path, false)) {
            SQLProvider provider = build(type, pool);
            assertEquals(List.of(2), page(provider, 0, 5));
        }
    }

    @ParameterizedTest
    @CsvSource({"DuckDB, true", "DuckDB, false", "H2, true", "H2, false"})
    void replacementConnectionSeesOnlyCommittedRows(ConnectionType type, boolean inMemory) throws Exception {
        String memoryPrefix = type == ConnectionType.DuckDB ? "jdbc:duckdb:memory:" : "jdbc:h2:mem:";
        try (SQLConnectionPool pool = inMemory
                ? pool(type, memoryPrefix + UUID.randomUUID(), 2, true)
                : filePool(type, directory.resolve("renewal").toString().replace('\\', '/'), true)) {
            SQLProvider provider = build(type, pool);
            // Keep the named database alive and force all provider work through the other slot.
            try (Connection keeper = success(pool::getConnection)) {
                EmbeddedDataSourceTest.<SQLOperationResult>success(handler -> provider.executeStatement(
                        "CREATE TABLE events(id INTEGER PRIMARY KEY, note VARCHAR(60))", null, handler));
                write(provider, "events", 1, "committed", true);
                write(provider, "events", 2, "rolled back", false);
                pool.discardConnection(success(pool::getConnection));
                assertTrue(pool.getAvailableConnections().isEmpty());
                assertEquals(List.of(1), page(provider, 0, 5));
                write(provider, "events", 3, "after renewal", true);
                try (var statement = keeper.createStatement();
                     var rows = statement.executeQuery("SELECT id FROM events ORDER BY id")) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1));
                    assertTrue(rows.next());
                    assertEquals(3, rows.getInt(1));
                    assertFalse(rows.next());
                }
            }
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertEquals(2, pool.getAvailableConnections().size());
        }
    }

    @ParameterizedTest
    @EnumSource(value = ConnectionType.class, names = {"DuckDB", "H2"})
    void namedMemoryDatabaseSupportsOrderedParameterizedPages(ConnectionType type) throws Exception {
        try (SQLConnectionPool pool = type == ConnectionType.DuckDB
                ? new DuckDbConnectionPool(null, new DuckDbConnectionOptions("jdbc:duckdb:memory:approok_pages"), 2, true)
                : new H2ConnectionPool(null, new H2ConnectionOptions("jdbc:h2:mem:approok_pages"), 2, true)) {
            SQLProvider provider = build(type, pool);
            EmbeddedDataSourceTest.<SQLOperationResult>success(handler -> provider.executeStatement(
                    "CREATE TABLE events(id INTEGER PRIMARY KEY, note VARCHAR(60))", null, handler));
            EmbeddedDataSourceTest.<SQLOperationResult>success(handler -> provider.executeStatement(
                    "INSERT INTO events VALUES (5, 'a'), (2, 'b'), (4, 'c'), (1, 'd'), (3, 'e')", null, handler));
            assertEquals(List.of(1, 2), page(provider, 0, 2));
            assertEquals(List.of(3, 4), page(provider, 2, 2));
            assertEquals(List.of(5), page(provider, 4, 2));
        }
    }

    @Test
    void rejectsAnotherDriversUrlBeforeOpeningConnections() throws Exception {
        try (var pool = new H2ConnectionPool(null, new H2ConnectionOptions("jdbc:duckdb:test"), 1, true)) {
            AsyncResult<SQLProvider> result = await(DataSourceProviderBuilder.sqlProvider()
                    .setConnectionType(ConnectionType.H2).setSqlConnectionPool(pool)::build);
            assertTrue(result.failed());
            assertInstanceOf(IllegalArgumentException.class, result.cause());
            assertTrue(pool.getAvailableConnections().isEmpty());
        }
    }

    @ParameterizedTest
    @CsvSource({
            "DuckDB, jdbc:duckdb:",
            "DuckDB, jdbc:duckdb:memory:;threads=1",
            "DuckDB, jdbc:duckdb::memory:",
            "H2, jdbc:h2:mem:;MODE=PostgreSQL",
            "H2, jdbc:h2:."
    })
    void unnamedMemoryWorksWithOnePhysicalConnectionAndRejectsBiggerPools(ConnectionType type, String url)
            throws Exception {
        for (boolean preInitialize : List.of(false, true)) {
            try (SQLConnectionPool pool = pool(type, url, 2, preInitialize)) {
                var result = EmbeddedDataSourceTest.<SQLProvider>await(DataSourceProviderBuilder.sqlProvider()
                        .setConnectionType(type).setSqlConnectionPool(pool)::build);
                assertInstanceOf(IllegalArgumentException.class, result.cause());
                assertTrue(result.cause().getMessage().contains("unnamed in-memory"));
                assertTrue(pool.getAvailableConnections().isEmpty());
            }
        }
        try (SQLConnectionPool pool = pool(type, url, 1, true)) {
            SQLProvider provider = build(type, pool);
            EmbeddedDataSourceTest.<SQLOperationResult>success(handler -> provider.executeStatement(
                    "CREATE TABLE events(id INTEGER PRIMARY KEY, note VARCHAR(60))", null, handler));
            assertEquals(1, write(provider, "events", 2, "committed", true));
            assertEquals(List.of(2), page(provider, 0, 5));
        }
    }

    static SQLProvider build(ConnectionType type, SQLConnectionPool pool) throws Exception {
        return success(DataSourceProviderBuilder.sqlProvider().setConnectionType(type).setSqlConnectionPool(pool)::build);
    }

    static long write(SQLProvider provider, String table, int id, String note, boolean commit) throws Exception {
        SQLTransaction write = success(provider::beginTransaction);
        try {
            SQLUpdateResult inserted = success(handler -> write.executeUpdate(
                    "INSERT INTO " + table + " VALUES (?, ?)", QueryParameter.of(id, note), handler));
            assertEquals(commit ? TransactionOutcome.COMMITTED : TransactionOutcome.ROLLED_BACK,
                    success(commit ? write::commit : write::rollback));
            return inserted.getAffectedRowCount();
        } finally {
            success(write::closeAsync);
        }
    }

    private static SQLConnectionPool filePool(ConnectionType type, String path, boolean preInitialize) {
        String url = (type == ConnectionType.DuckDB ? "jdbc:duckdb:" : "jdbc:h2:") + path;
        return pool(type, url, 2, preInitialize);
    }

    private static SQLConnectionPool pool(ConnectionType type, String url, int size, boolean preInitialize) {
        return type == ConnectionType.DuckDB
                ? new DuckDbConnectionPool(null, new DuckDbConnectionOptions(url), size, preInitialize)
                : new H2ConnectionPool(null, new H2ConnectionOptions(url), size, preInitialize);
    }

    private static List<Integer> page(SQLProvider provider, long offset, int size) throws Exception {
        QueryResult page = success(handler -> provider.executeQuery(
                "SELECT id AS \"id\" FROM events WHERE id >= ? ORDER BY id;", offset, size, QueryParameter.of(1), handler));
        return page.toJsonArray().stream().map(row -> row.getInteger("id")).toList();
    }

    static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var completed = new CompletableFuture<AsyncResult<T>>();
        operation.accept(completed::complete);
        return completed.get(25, TimeUnit.SECONDS);
    }

    static <T> T success(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        AsyncResult<T> result = await(operation);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
        return result.result();
    }
}
