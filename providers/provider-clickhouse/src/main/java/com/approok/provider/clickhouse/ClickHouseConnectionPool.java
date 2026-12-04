package com.approok.provider.clickhouse;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.JdbcUrlConnectionPool;

/** Owns physical JDBC connections for ClickHouse. */
public final class ClickHouseConnectionPool extends JdbcUrlConnectionPool {
    /** Creates a pool with the requested capacity and prefill policy. */
    public ClickHouseConnectionPool(Context context, ClickHouseConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    protected Driver driver() {
        return new com.clickhouse.jdbc.ClickHouseDriver();
    }

    @Override
    public void getConnection(boolean autoCommit, Handler<AsyncResult<Connection>> handler) {
        if (!autoCommit) {
            handler.handle(Future.failedFuture(new SQLFeatureNotSupportedException(
                    "ClickHouse leases require auto-commit mode")));
            return;
        }
        super.getConnection(true, handler);
    }

    @Override
    public Connection createConnection() throws SQLException {
        Connection connection = super.createConnection();
        // The driver can construct a connection before authenticating an HTTP query.
        try (var check = connection.createStatement()) {
            check.setQueryTimeout(5);
            try (var result = check.executeQuery("SELECT 1")) {
                if (!result.next()) throw new SQLException("ClickHouse connection check returned no rows");
            }
        } catch (SQLException | RuntimeException error) {
            try {
                connection.close();
            } catch (SQLException | RuntimeException cleanup) {
                error.addSuppressed(cleanup);
            }
            throw error;
        }
        return connection;
    }
}
