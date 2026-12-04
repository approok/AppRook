package com.approok.provider.core.sql;

import java.sql.Statement;

/** Per-command JDBC batch counts. The transaction owner still decides commit or rollback. */
public final class SQLBatchResult {
    private final long[] updateCounts;

    /** Copies counts so callers cannot alter the recorded result. */
    SQLBatchResult(long[] counts) { updateCounts = counts.clone(); }

    /**
     * Returns a defensive copy, including JDBC SUCCESS_NO_INFO or EXECUTE_FAILED sentinels.
     *
     * @return the update counts
     */
    public long[] getUpdateCounts() { return updateCounts.clone(); }

    /**
     * Returns the total affected rows, or SUCCESS_NO_INFO when any successful count is unknown.
     *
     * @return the affected row count
     */
    public long getAffectedRowCount() {
        long total = 0;
        for (long count : updateCounts) {
            if (count == Statement.EXECUTE_FAILED) return Statement.EXECUTE_FAILED;
            if (count == Statement.SUCCESS_NO_INFO) return Statement.SUCCESS_NO_INFO;
            total += count;
        }
        return total;
    }
}
