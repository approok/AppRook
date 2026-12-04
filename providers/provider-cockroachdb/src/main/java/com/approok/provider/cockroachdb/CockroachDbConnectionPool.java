package com.approok.provider.cockroachdb;

import java.sql.Driver;

import com.approok.core.Context;
import com.approok.provider.core.sql.JdbcUrlConnectionPool;

/** Owns physical JDBC connections for CockroachDB. */
public final class CockroachDbConnectionPool extends JdbcUrlConnectionPool {
    /** Creates a pool with the requested capacity and prefill policy. */
    public CockroachDbConnectionPool(Context context, CockroachDbConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    protected Driver driver() {
        return new org.postgresql.Driver();
    }
}
