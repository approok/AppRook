package com.approok.provider.yugabytedb;

import com.approok.provider.core.sql.SQLProvider;

/**
 * Asynchronous YugabyteDB YSQL implementation of the shared SQL provider. Configure a
 * matching connection pool before submitting queries, updates or transactions.
 */
public class YgSQLProvider extends SQLProvider {
    /** Creates a provider; configure its pool before executing SQL. */
    public YgSQLProvider() { }
    /** Builds row-limited SQL without executing or acquiring a connection. */
    @Override public String generateLimittedQuery(String query, long fetchSize) { return "select wilabsLimitedQuery.* from ( " + query + " ) wilabsLimitedQuery LIMIT " + fetchSize; }
    /** Builds offset/limit SQL; execution is dispatched by the common provider. */
    @Override public String generateSeekQuery(String query, long offset, long fetchSize) { return "select wilabsLimitedQuery.* from ( " + query + " ) wilabsLimitedQuery LIMIT " + fetchSize + " OFFSET " + offset; }
}
