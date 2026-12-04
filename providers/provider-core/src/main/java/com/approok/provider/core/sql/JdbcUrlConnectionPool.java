package com.approok.provider.core.sql;

import java.sql.Connection;
import java.sql.Driver;
import java.sql.SQLException;

import com.approok.core.Context;

/** Shared pool for a JDBC driver that accepts a URL and connection properties. */
public abstract class JdbcUrlConnectionPool extends SQLConnectionPool {
    protected JdbcUrlConnectionPool(Context context, JdbcUrlConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    /** Supplies the selected adapter's driver when the pool opens a connection. */
    protected abstract Driver driver();

    /** Validates driver settings even when the pool is configured to open connections lazily. */
    public void validateConfiguration() {
        ((JdbcUrlConnectionOptions) getSqlConnectionOptions()).validatePoolSize(getPoolSize());
    }

    @Override
    public Connection createConnection() throws SQLException {
        JdbcUrlConnectionOptions options = (JdbcUrlConnectionOptions) getSqlConnectionOptions();
        validateConfiguration();
        Connection connection = driver().connect(options.getConnectionURL(), options.driverProperties());
        if (connection == null) {
            throw new SQLException("The selected driver rejected the JDBC URL");
        }
        return connection;
    }
}
