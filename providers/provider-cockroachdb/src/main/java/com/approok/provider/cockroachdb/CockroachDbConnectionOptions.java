package com.approok.provider.cockroachdb;

import com.approok.provider.core.sql.JdbcUrlConnectionOptions;

/** Driver URL and optional credentials for CockroachDB. */
public final class CockroachDbConnectionOptions extends JdbcUrlConnectionOptions {
    private static final long serialVersionUID = 1L;

    /** Creates settings from a CockroachDB JDBC URL. */
    public CockroachDbConnectionOptions(String url) {
        super("jdbc:postgresql:", url);
    }
}
