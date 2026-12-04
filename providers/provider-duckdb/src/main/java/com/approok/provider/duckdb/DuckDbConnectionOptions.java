package com.approok.provider.duckdb;

import com.approok.provider.core.sql.JdbcUrlConnectionOptions;

/** Driver URL and optional credentials for DuckDB. */
public final class DuckDbConnectionOptions extends JdbcUrlConnectionOptions {
    private static final long serialVersionUID = 1L;

    /** Creates settings from a DuckDB JDBC URL. */
    public DuckDbConnectionOptions(String url) {
        super("jdbc:duckdb:", url);
    }

    @Override
    protected boolean isConnectionScoped(String target) {
        return target.isEmpty() || target.equals(":memory:") || target.equals("memory:");
    }
}
