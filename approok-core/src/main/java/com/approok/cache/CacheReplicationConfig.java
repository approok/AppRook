package com.approok.cache;

import java.io.Serializable;

/**
 * Bounds replication work per cache. Pending bytes are measured using serialized
 * payload sizes. Receipt budgets apply to the bookkeeping used for ordered delivery
 * and handoff. Set budgets before creating the cache.
 */
public final class CacheReplicationConfig implements Serializable {

    /** Creates a cache replication configuration with its default settings. */
    public CacheReplicationConfig() {
    }
    private static final long serialVersionUID = 1L;
    /** Maximum pending entries. */
    private int maxPendingEntries = 10_000;
    /** Maximum pending bytes. */
    private long maxPendingBytes = 64L * 1024 * 1024;
    /** Maximum attempts. */
    private int maxAttempts = 8;
    /** Retry delay in milliseconds. */
    private long retryDelayMs = 250;
    /** Maximum retry delay in milliseconds. */
    private long maxRetryDelayMs = 30_000;
    /** Maximum receipt streams. */
    private int maxReceiptStreams = 1024;
    /** Maximum receipt bytes. */
    private long maxReceiptBytes = 64L * 1024 * 1024;

    /** {@return the configured outstanding replication records} */
    public int getMaxPendingEntries() { return maxPendingEntries; }
    /**
     * Configures outstanding replication records.
     * @param value positive setting
     * @return this configuration
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public CacheReplicationConfig setMaxPendingEntries(int value) {
        if (value <= 0) throw new IllegalArgumentException("maxPendingEntries must be positive");
        maxPendingEntries = value; return this;
    }
    /** {@return the configured serialized bytes of outstanding replication payloads} */
    public long getMaxPendingBytes() { return maxPendingBytes; }
    /**
     * Configures serialized bytes of outstanding replication payloads.
     * @param value positive setting
     * @return this configuration
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public CacheReplicationConfig setMaxPendingBytes(long value) {
        if (value <= 0) throw new IllegalArgumentException("maxPendingBytes must be positive");
        maxPendingBytes = value; return this;
    }
    /** {@return the configured delivery attempts before the entry is blocked} */
    public int getMaxAttempts() { return maxAttempts; }
    /**
     * Configures delivery attempts before the entry is blocked.
     * @param value positive setting
     * @return this configuration
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public CacheReplicationConfig setMaxAttempts(int value) {
        if (value <= 0) throw new IllegalArgumentException("maxAttempts must be positive");
        maxAttempts = value; return this;
    }
    /** {@return the configured initial retry delay in milliseconds} */
    public long getRetryDelayMs() { return retryDelayMs; }
    /**
     * Configures initial retry delay in milliseconds.
     * @param value positive setting
     * @return this configuration
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public CacheReplicationConfig setRetryDelayMs(long value) {
        if (value <= 0) throw new IllegalArgumentException("retryDelayMs must be positive");
        retryDelayMs = value; return this;
    }
    /** {@return the configured maximum retry delay in milliseconds} */
    public long getMaxRetryDelayMs() { return maxRetryDelayMs; }
    /**
     * Configures maximum retry delay in milliseconds.
     * @param value positive setting
     * @return this configuration
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public CacheReplicationConfig setMaxRetryDelayMs(long value) {
        if (value <= 0) throw new IllegalArgumentException("maxRetryDelayMs must be positive");
        maxRetryDelayMs = value; return this;
    }
    /** {@return the configured bytes charged to stored receipts} */
    public long getMaxReceiptBytes() { return maxReceiptBytes; }
    /**
     * Configures bytes charged to stored receipts.
     * @param value positive setting
     * @return this configuration
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public CacheReplicationConfig setMaxReceiptBytes(long value) {
        if (value <= 0) throw new IllegalArgumentException("maxReceiptBytes must be positive");
        maxReceiptBytes = value; return this;
    }
    /** {@return the configured receipt streams retained for the cache} */
    public int getMaxReceiptStreams() { return maxReceiptStreams; }
    /**
     * Configures receipt streams retained for the cache.
     * @param value positive setting
     * @return this configuration
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public CacheReplicationConfig setMaxReceiptStreams(int value) {
        if (value <= 0) throw new IllegalArgumentException("maxReceiptStreams must be positive");
        maxReceiptStreams = value; return this;
    }
}
