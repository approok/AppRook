package com.approok.provider.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.h2.jdbc.JdbcConnection;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import com.approok.core.async.AsyncResult;
import com.approok.provider.SQLProviderBuilder;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLConnectionPool;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.core.sql.types.LetterCaseType;
import com.approok.provider.mssql.*;
import com.approok.provider.mysql.*;
import com.approok.provider.postgresql.*;
import com.approok.provider.yugabytedb.*;

/** Verifies that the JDBC pool discards an invalid connection and allocates a replacement. */
class InvalidConnectionReplacementTest {

    /** Creates an invalid connection replacement test with default field values. */
    InvalidConnectionReplacementTest() {
    }
    /**
     * Checks that checkout can deliver a replacement when closing an invalid connection fails.
     *
     * @param type provider adapter under test
     * @throws Exception the operation reports an error
     */
    @ParameterizedTest(name = "{0} completes the original query on the replacement connection")
    @EnumSource(value = ConnectionType.class, names = {"MySQL", "PostgreSQL", "MsSQL", "YugaByteDB"})
    void invalidConnectionCloseFailureDoesNotFailTheRequest(ConnectionType type) throws Exception {
        Connections connections = new Connections();
        try (Connection observer = DriverManager.getConnection(connections.url);
             Statement sql = observer.createStatement();
             SQLConnectionPool pool = pool(type, connections)) {
            sql.execute("CREATE SEQUENCE executions START WITH 1");
            CompletableFuture<AsyncResult<SQLProvider>> built = new CompletableFuture<>();
            new SQLProviderBuilder().setConnectionType(type).setSqlConnectionPool(pool)
                    .withDefaultColumnLetterCase(LetterCaseType.LOWER).build(built::complete);
            AsyncResult<SQLProvider> ready = built.get(5, TimeUnit.SECONDS);
            assertTrue(ready.succeeded(), () -> String.valueOf(ready.cause()));
            assertEquals(1, connections.opened);
            assertEquals(1, pool.getAvailableConnections().size());

            connections.invalidateFirst = true;
            CompletableFuture<AsyncResult<QueryResult>> reply = new CompletableFuture<>();
            ready.result().executeQuery("SELECT SESSION_ID() AS sid, NEXT VALUE FOR executions AS n", reply::complete);
            AsyncResult<QueryResult> result = reply.get(5, TimeUnit.SECONDS);

            assertEquals(1, connections.invalidChecks);
            assertEquals(1, connections.failedCloses);
            assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
            assertEquals(2, connections.opened);
            var rows = result.result().toJsonArray();
            assertEquals(1, rows.size());
            try (Statement replacement = connections.replacement.createStatement();
                 ResultSet session = replacement.executeQuery("SELECT SESSION_ID()")) {
                assertTrue(session.next());
                assertEquals(session.getInt(1), rows.getFirst().getInteger("sid"));
            }
            assertEquals(1L, rows.getFirst().getLong("n"));
            try (ResultSet next = sql.executeQuery("SELECT NEXT VALUE FOR executions")) {
                assertTrue(next.next());
                assertEquals(2L, next.getLong(1), "The request must execute its SQL exactly once");
            }
            assertEquals(0, pool.getAllocatedConnectionCount());
            assertEquals(1, pool.getAvailableConnections().size());
        }
    }

    private static SQLConnectionPool pool(ConnectionType type, Connections connections) {
        return switch (type) {
            case MySQL -> new MySQLConnectionPool(null, new MySQLConnectionOptions(), 1, true) {
                @Override public Connection createConnection() throws SQLException { return connections.open(); }
            };
            case PostgreSQL -> new PgSQLConnectionPool(null, new PgSQLConnectionOptions(), 1, true) {
                @Override public Connection createConnection() throws SQLException { return connections.open(); }
            };
            case MsSQL -> new MsSQLConnectionPool(null, new MsSQLConnectionOptions(), 1, true) {
                @Override public Connection createConnection() throws SQLException { return connections.open(); }
            };
            case YugaByteDB -> new YgSQLConnectionPool(null, new YgSQLConnectionOptions(), 1, true) {
                @Override public Connection createConnection() throws SQLException { return connections.open(); }
            };
            default -> throw new IllegalArgumentException("Unsupported adapter: " + type);
        };
    }

    /**
     * H2 fixture that records pool activity and can invalidate or fail cleanup of the first connection.
     * Subsequent opens create the replacement connection used by assertions.
     */
    private static final class Connections {
        final String url = "jdbc:h2:mem:" + UUID.randomUUID();
        int opened;
        int invalidChecks;
        int failedCloses;
        boolean invalidateFirst;
        Connection replacement;

        Connection open() throws SQLException {
            if (++opened == 1) {
                return new JdbcConnection(url, new Properties(), "", "", false) {
                    @Override public boolean isValid(int timeout) {
                        if (!invalidateFirst) return super.isValid(timeout);
                        invalidChecks++;
                        return false;
                    }

                    @Override public void close() throws SQLException {
                        super.close();
                        if (invalidateFirst) {
                            failedCloses++;
                            throw new SQLException("Injected close failure on invalid connection", "08006");
                        }
                    }
                };
            }
            replacement = DriverManager.getConnection(url);
            return replacement;
        }
    }
}
