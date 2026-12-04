package com.approok.provider.oracle;

import com.approok.provider.core.sql.SQLProvider;

/**
 * Asynchronous Oracle implementation of the shared SQL provider. Configure a
 * matching connection pool before submitting queries, updates or transactions.
 */
public class OracleProvider extends SQLProvider {
    /** Creates a provider; configure its pool before executing SQL. */
    public OracleProvider() { }
    /** Builds row-limited SQL without executing or acquiring a connection. */
    @Override public String generateLimittedQuery(String query, long fetchSize) { return generateSeekQuery(query, 0, fetchSize); }
    /** Builds offset/limit SQL; execution is dispatched by the common provider. */
    @Override public String generateSeekQuery(String query, long offset, long fetchSize) { return query + " OFFSET " + offset + " ROWS FETCH NEXT " + fetchSize + " ROWS ONLY"; }
}
