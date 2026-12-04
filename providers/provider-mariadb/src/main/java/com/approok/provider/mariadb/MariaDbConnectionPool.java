package com.approok.provider.mariadb;

import java.sql.Connection;
import java.sql.SQLException;

import org.mariadb.jdbc.Driver;

import com.approok.core.Context;
import com.approok.provider.core.sql.SQLConnectionPool;

/** Uses native MariaDB Connector/J connections in the shared AppRook SQL pool. */
public class MariaDbConnectionPool extends SQLConnectionPool {

    /**
     * Creates a pool of native MariaDB connections.
     *
     * @param options the MariaDB endpoint and driver settings
     * @param size the pool capacity
     * @param preInitialize whether to open the initial connections before checkout
     * @param context the AppRook runtime context
     */
    public MariaDbConnectionPool(Context context, MariaDbConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    public Connection createConnection() throws SQLException {
        var options = getSqlConnectionOptions();
        Connection connection = new Driver().connect(options.jdbcUrl(), options.driverProperties());
        if (connection == null) throw new SQLException("MariaDB Connector/J did not accept the configured URL");
        return connection;
    }

    @Override
    public MariaDbConnectionOptions getSqlConnectionOptions() {
        return (MariaDbConnectionOptions) super.getSqlConnectionOptions();
    }
}
