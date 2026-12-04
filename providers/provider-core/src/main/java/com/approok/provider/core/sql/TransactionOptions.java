package com.approok.provider.core.sql;

import java.sql.Connection;

/** Settings copied when a transaction starts. All timeout values are milliseconds. */
public final class TransactionOptions {
    private long acquireTimeoutMillis = 30_000;
    private long timeoutMillis = 60_000;
    private long idleTimeoutMillis = 30_000;
    private long statementTimeoutMillis;
    private long cleanupTimeoutMillis = 5_000;
    private Integer isolation;
    private Boolean readOnly;

    /** Creates defaults with bounded acquisition, transaction, idle and cleanup times. */
    public TransactionOptions() { }

    /**
     * Copies settings so later caller mutations cannot change a running transaction.
     *
     * @param source source for this operation
     */
    public TransactionOptions(TransactionOptions source) {
        acquireTimeoutMillis = source.acquireTimeoutMillis;
        timeoutMillis = source.timeoutMillis;
        idleTimeoutMillis = source.idleTimeoutMillis;
        statementTimeoutMillis = source.statementTimeoutMillis;
        cleanupTimeoutMillis = source.cleanupTimeoutMillis;
        isolation = source.isolation;
        readOnly = source.readOnly;
    }

    /**
     * Returns how long acquisition may wait for a pool slot.
     *
     * @return the acquire timeout in milliseconds
     */
    public long getAcquireTimeoutMillis() { return acquireTimeoutMillis; }
    /**
     * Sets a positive acquisition deadline.
     *
     * @param value new acquire timeout in milliseconds
     * @return this transaction options
     */
    public TransactionOptions setAcquireTimeoutMillis(long value) { acquireTimeoutMillis = positive(value); return this; }
    /**
     * Returns the total lifetime limit after acquisition; zero disables it.
     *
     * @return the timeout in milliseconds
     */
    public long getTimeoutMillis() { return timeoutMillis; }
    /**
     * Sets the total lifetime limit; zero disables it.
     *
     * @param value new timeout in milliseconds
     * @return this transaction options
     */
    public TransactionOptions setTimeoutMillis(long value) { timeoutMillis = nonnegative(value); return this; }
    /**
     * Returns the maximum interval without an accepted operation; zero disables it.
     *
     * @return the idle timeout in milliseconds
     */
    public long getIdleTimeoutMillis() { return idleTimeoutMillis; }
    /**
     * Sets the idle limit; zero disables it. Running statements are not idle.
     *
     * @param value new idle timeout in milliseconds
     * @return this transaction options
     */
    public TransactionOptions setIdleTimeoutMillis(long value) { idleTimeoutMillis = nonnegative(value); return this; }
    /**
     * Returns the per-statement limit; zero uses the driver's default.
     *
     * @return the statement timeout in milliseconds
     */
    public long getStatementTimeoutMillis() { return statementTimeoutMillis; }
    /**
     * Sets the statement limit; JDBC query timeouts round up to whole seconds.
     *
     * @param value new statement timeout in milliseconds
     * @return this transaction options
     */
    public TransactionOptions setStatementTimeoutMillis(long value) { statementTimeoutMillis = nonnegative(value); return this; }
    /**
     * Returns the grace period before an unresponsive connection is discarded.
     *
     * @return the cleanup timeout in milliseconds
     */
    public long getCleanupTimeoutMillis() { return cleanupTimeoutMillis; }
    /**
     * Sets a positive cleanup grace period.
     *
     * @param value new cleanup timeout in milliseconds
     * @return this transaction options
     */
    public TransactionOptions setCleanupTimeoutMillis(long value) { cleanupTimeoutMillis = positive(value); return this; }
    /**
     * Returns requested JDBC isolation, or null to keep the database default.
     *
     * @return the isolation
     */
    public Integer getIsolation() { return isolation; }
    /**
     * Requests a JDBC isolation level; unsupported levels fail before work starts.
     *
     * @param value new isolation
     * @return this transaction options
     */
    public TransactionOptions setIsolation(Integer value) {
        if (value != null && value != Connection.TRANSACTION_READ_UNCOMMITTED
                && value != Connection.TRANSACTION_READ_COMMITTED
                && value != Connection.TRANSACTION_REPEATABLE_READ && value != Connection.TRANSACTION_SERIALIZABLE)
            throw new IllegalArgumentException("Unsupported JDBC isolation constant");
        isolation = value; return this;
    }
    /**
     * Returns requested read-only mode, or null to preserve the pool baseline.
     *
     * @return the read only
     */
    public Boolean getReadOnly() { return readOnly; }
    /**
     * Requests read-only mode before the first statement.
     *
     * @param value new read only
     * @return this transaction options
     */
    public TransactionOptions setReadOnly(Boolean value) { readOnly = value; return this; }
    /** Checks a strictly positive duration. */
    private static long positive(long value) { if (value <= 0) throw new IllegalArgumentException("Timeout must be positive"); return value; }
    /** Checks a duration that can be disabled with zero. */
    private static long nonnegative(long value) { if (value < 0) throw new IllegalArgumentException("Timeout cannot be negative"); return value; }
}
