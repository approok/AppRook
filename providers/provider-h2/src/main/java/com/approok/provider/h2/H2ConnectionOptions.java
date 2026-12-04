package com.approok.provider.h2;

import com.approok.provider.core.sql.JdbcUrlConnectionOptions;

/** Driver URL and optional credentials for H2. */
public final class H2ConnectionOptions extends JdbcUrlConnectionOptions {
    private static final long serialVersionUID = 1L;

    /** Creates settings from a H2 JDBC URL. */
    public H2ConnectionOptions(String url) {
        super("jdbc:h2:", url);
    }

    @Override
    protected boolean isConnectionScoped(String target) {
        return target.equals("mem:") || target.equals(".");
    }
}
