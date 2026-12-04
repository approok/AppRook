package com.approok.provider.sqlite;

import com.approok.provider.core.sql.SQLProvider;

/** SQLite dialect for the shared asynchronous JDBC provider. */
public class SQLiteProvider extends SQLProvider {

    /** Creates a SQLite provider before a connection pool has been attached. */
    public SQLiteProvider() {
    }

    @Override
    public String generateLimittedQuery(String query, long fetchSize) {
        return generateSeekQuery(query, 0, fetchSize);
    }

    @Override
    public String generateSeekQuery(String query, long offset, long fetchSize) {
        return "select wilabsLimitedQuery.* from ( " + query + " ) wilabsLimitedQuery"
                + " LIMIT " + fetchSize + " OFFSET " + offset;
    }
}
