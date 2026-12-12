package com.approok.provider.snowflake;

import java.sql.Driver;

import com.approok.core.Context;
import com.approok.provider.core.sql.JdbcUrlConnectionPool;

import net.snowflake.client.api.driver.SnowflakeDriver;

/** Owns Snowflake JDBC sessions through the shared AppRook pool. */
public final class SnowflakeConnectionPool extends JdbcUrlConnectionPool {
    /** Creates a pool with the requested capacity and prefill policy. */
    public SnowflakeConnectionPool(Context context, SnowflakeConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    protected Driver driver() {
        return SnowflakeDriver.INSTANCE;
    }

    @Override
    public void validateConfiguration() {
        super.validateConfiguration();
        ((SnowflakeConnectionOptions) getSqlConnectionOptions()).validateEndpoint();
    }
}
