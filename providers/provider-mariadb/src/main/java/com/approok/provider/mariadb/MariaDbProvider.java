package com.approok.provider.mariadb;

import com.approok.provider.core.sql.SQLProvider;

/** MariaDB dialect for the shared asynchronous SQL provider. */
public class MariaDbProvider extends SQLProvider {

    /** Creates a MariaDB provider before a connection pool has been attached. */
    public MariaDbProvider() {
    }

    @Override
    public String generateLimittedQuery(String query, long fetchSize) {
        return generateSeekQuery(query, 0, fetchSize);
    }

    @Override
    public String generateSeekQuery(String query, long offset, long fetchSize) {
        return "( " + query + " ) LIMIT " + fetchSize + " OFFSET " + offset;
    }
}
