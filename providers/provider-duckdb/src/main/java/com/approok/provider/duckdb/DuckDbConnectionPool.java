package com.approok.provider.duckdb;

import java.sql.Driver;

import com.approok.core.Context;
import com.approok.provider.core.sql.JdbcUrlConnectionPool;

/** Owns physical JDBC connections for DuckDB. */
public final class DuckDbConnectionPool extends JdbcUrlConnectionPool {
    /** Creates a pool with the requested capacity and prefill policy. */
    public DuckDbConnectionPool(Context context, DuckDbConnectionOptions options, int size, boolean preInitialize) {
        super(context, options, size, preInitialize);
    }

    @Override
    protected Driver driver() {
        return new org.duckdb.DuckDBDriver();
    }
}
