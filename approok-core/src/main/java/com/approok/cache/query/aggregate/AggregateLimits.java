package com.approok.cache.query.aggregate;

import java.io.Serializable;

/**
 * Budgets for scan size, distinct tracking and evaluator time. An evaluation that
 * exceeds its effective budget fails. Distinct bytes measure the encoded values
 * used for identity. The recipient can impose tighter ceilings.
 */
public final class AggregateLimits implements Serializable {

    /** Creates aggregate resource limits with their default values. */
    public AggregateLimits() {
    }
    private static final long serialVersionUID = 1L;
    /** Maximum scanned entries. */
    private long maxScannedEntries = 50_000;
    /** Maximum distinct entries. */
    private int maxDistinctEntries = 25_000;
    /** Maximum distinct bytes. */
    private long maxDistinctBytes = 4L * 1024 * 1024;
    /** Maximum execution in milliseconds. */
    private int maxExecutionMillis = 2_000;

    /** {@return the maximum number of visited cache entries} */
    public long getMaxScannedEntries() { return maxScannedEntries; }
    /**
     * Sets the cap on the number of visited cache entries.
     * @param value positive limit
     * @return this budget
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public AggregateLimits setMaxScannedEntries(long value) {
        if (value <= 0) throw new IllegalArgumentException("maxScannedEntries must be positive");
        maxScannedEntries = value; return this;
    }
    /** {@return the maximum number of distinct values tracked} */
    public int getMaxDistinctEntries() { return maxDistinctEntries; }
    /**
     * Sets the cap on the number of distinct values tracked.
     * @param value positive limit
     * @return this budget
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public AggregateLimits setMaxDistinctEntries(int value) {
        if (value <= 0) throw new IllegalArgumentException("maxDistinctEntries must be positive");
        maxDistinctEntries = value; return this;
    }
    /** {@return the maximum bytes of canonical distinct values tracked} */
    public long getMaxDistinctBytes() { return maxDistinctBytes; }
    /**
     * Sets the cap on the bytes of canonical distinct values tracked.
     * @param value positive limit
     * @return this budget
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public AggregateLimits setMaxDistinctBytes(long value) {
        if (value <= 0) throw new IllegalArgumentException("maxDistinctBytes must be positive");
        maxDistinctBytes = value; return this;
    }
    /** {@return the maximum evaluation time in milliseconds} */
    public int getMaxExecutionMillis() { return maxExecutionMillis; }
    /**
     * Sets the cap on the evaluation time in milliseconds.
     * @param value positive limit
     * @return this budget
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public AggregateLimits setMaxExecutionMillis(int value) {
        if (value <= 0) throw new IllegalArgumentException("maxExecutionMillis must be positive");
        maxExecutionMillis = value; return this;
    }
    /**
     * Builds an independent budget with the smaller value for each limit.
     * @param ceiling limits to apply in addition to this budget
     * @return the resulting effective limits
     */
    public AggregateLimits boundedBy(AggregateLimits ceiling) {
        return new AggregateLimits()
                .setMaxScannedEntries(Math.min(maxScannedEntries, ceiling.maxScannedEntries))
                .setMaxDistinctEntries(Math.min(maxDistinctEntries, ceiling.maxDistinctEntries))
                .setMaxDistinctBytes(Math.min(maxDistinctBytes, ceiling.maxDistinctBytes))
                .setMaxExecutionMillis(Math.min(maxExecutionMillis, ceiling.maxExecutionMillis));
    }
}
