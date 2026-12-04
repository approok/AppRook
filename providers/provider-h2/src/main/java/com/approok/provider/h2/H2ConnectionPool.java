package com.approok.provider.h2;

import java.sql.Driver;

import com.approok.core.Context;
import com.approok.provider.core.sql.JdbcUrlConnectionPool;

/** Owns physical JDBC connections for H2. */
public final class H2ConnectionPool extends JdbcUrlConnectionPool {
    /** Creates a pool with the requested capacity and prefill policy. */
    public H2ConnectionPool(Context context, H2ConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    protected Driver driver() {
        return org.h2.Driver.load();
    }
}
