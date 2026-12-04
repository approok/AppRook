package com.approok.provider.clickhouse;

import com.approok.provider.core.sql.JdbcUrlConnectionOptions;

/** Driver URL and optional credentials for ClickHouse. */
public final class ClickHouseConnectionOptions extends JdbcUrlConnectionOptions {
    private static final long serialVersionUID = 1L;

    /** Creates settings from a ClickHouse JDBC URL. */
    public ClickHouseConnectionOptions(String url) {
        super("jdbc:clickhouse:", url);
    }
}
