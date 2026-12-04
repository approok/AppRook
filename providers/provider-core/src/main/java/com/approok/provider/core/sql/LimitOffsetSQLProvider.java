package com.approok.provider.core.sql;

/** Paginates a SELECT by applying LIMIT and OFFSET after its existing ORDER BY. */
public abstract class LimitOffsetSQLProvider extends SQLProvider {
    @Override
    public final String generateLimittedQuery(String query, long fetchSize) {
        return generateSeekQuery(query, 0, fetchSize);
    }

    @Override
    public final String generateSeekQuery(String query, long offset, long fetchSize) {
        String sql = query.stripTrailing();
        if (sql.endsWith(";")) {
            sql = sql.substring(0, sql.length() - 1);
        }
        return sql + "\nLIMIT " + fetchSize + " OFFSET " + offset;
    }
}
