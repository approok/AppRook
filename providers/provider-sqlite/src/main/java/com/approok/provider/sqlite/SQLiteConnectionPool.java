package com.approok.provider.sqlite;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Properties;

import com.approok.core.Context;
import com.approok.provider.core.sql.SQLConnectionPool;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;

/** Owns JDBC connections to a single SQLite file. Close the pool after outstanding work completes. */
public class SQLiteConnectionPool extends SQLConnectionPool {

    /**
     * Configures the shared JDBC pool for a SQLite file.
     * @param context optional context used for asynchronous calls
     * @param options database file and driver settings
     * @param size maximum number of pooled connections
     * @param preInitialize whether the builder should prefill the pool
     */
    public SQLiteConnectionPool(Context context, SQLiteConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    public Connection createConnection() throws SQLException {
        SQLiteConnectionOptions options = getSqlConnectionOptions();
        Properties properties = new Properties();
        var configured = options.getConfigurationProperties();
        if (configured != null) {
            for (String name : configured.stringPropertyNames()) {
                properties.setProperty(name, configured.getProperty(name));
            }
        }
        properties.putIfAbsent("foreign_keys", "true");
        var config = new SQLiteConfig(properties);
        config.setBusyTimeout(options.getBusyTimeoutMillis());
        var dataSource = new SQLiteDataSource(config);
        dataSource.setUrl(options.databaseUrl());
        return dataSource.getConnection();
    }

    @Override
    public SQLiteConnectionOptions getSqlConnectionOptions() {
        return (SQLiteConnectionOptions) super.getSqlConnectionOptions();
    }
}
