package com.approok.cache.snapshot;

import java.io.Serializable;

/**
 * Bounds and enables view storage on a target. Apply settings before startup.
 * Byte accounting for decoded views measures an estimate including object overhead.
 */
public final class SnapshotPolicy implements Serializable {

    /** Creates a snapshot policy with its default limits. */
    public SnapshotPolicy() {
    }
    private static final long serialVersionUID = 1L;
    /** Enabled. */
    private boolean enabled;
    /** Maximum rows. */
    private int maxRows = 25_000;
    /** Maximum serialized bytes. */
    private int maxSerializedBytes = 16 * 1024 * 1024;
    /** Maximum snapshot bytes. */
    private long maxSnapshotBytes = 64L * 1024 * 1024;
    /** Maximum total bytes. */
    private long maxTotalBytes = 128L * 1024 * 1024;
    /** Maximum snapshots. */
    private int maxSnapshots = 8;
    /** Maximum concurrent publishes. */
    private int maxConcurrentPublishes = 1;
    /** Maximum publish in milliseconds. */
    private int maxPublishMillis = 5_000;

    /** {@return whether the target admits snapshot operations, false by default} */
    public boolean isEnabled() { return enabled; }
    /**
     * Selects whether to accept snapshot operations.
     * @param v true to enable storage before deployment
     * @return this policy
     */
    public SnapshotPolicy setEnabled(boolean v) { enabled = v; return this; }
    /** {@return the maximum rows in one publication} */
    public int getMaxRows() { return maxRows; }
    /**
     * Sets the cap on rows in one publication.
     * @param v positive limit
     * @return this policy
     * @throws IllegalArgumentException if the limit is outside the permitted range
     */
    public SnapshotPolicy setMaxRows(int v) { positive(v); maxRows = v; return this; }
    /** {@return the maximum wire bytes for a publication including its header} */
    public int getMaxSerializedBytes() { return maxSerializedBytes; }
    /**
     * Sets the cap on wire bytes for a publication including its header.
     * @param v positive limit, at most 16 MiB
     * @return this policy
     * @throws IllegalArgumentException if the limit is outside the permitted range
     */
    public SnapshotPolicy setMaxSerializedBytes(int v) { positive(v); if (v > 16 * 1024 * 1024) throw new IllegalArgumentException("Snapshot wire ceiling is 16 MiB"); maxSerializedBytes = v; return this; }
    /** {@return the maximum estimated decoded bytes per view} */
    public long getMaxSnapshotBytes() { return maxSnapshotBytes; }
    /**
     * Sets the cap on estimated decoded bytes per view.
     * @param v positive limit
     * @return this policy
     * @throws IllegalArgumentException if the limit is outside the permitted range
     */
    public SnapshotPolicy setMaxSnapshotBytes(long v) { positive(v); maxSnapshotBytes = v; return this; }
    /** {@return the maximum accounted bytes across resident views and reservations} */
    public long getMaxTotalBytes() { return maxTotalBytes; }
    /**
     * Sets the cap on accounted bytes across resident views and reservations.
     * @param v positive limit
     * @return this policy
     * @throws IllegalArgumentException if the limit is outside the permitted range
     */
    public SnapshotPolicy setMaxTotalBytes(long v) { positive(v); maxTotalBytes = v; return this; }
    /** {@return the maximum scope slots} */
    public int getMaxSnapshots() { return maxSnapshots; }
    /**
     * Sets the cap on scope slots.
     * @param v positive limit
     * @return this policy
     * @throws IllegalArgumentException if the limit is outside the permitted range
     */
    public SnapshotPolicy setMaxSnapshots(int v) { positive(v); maxSnapshots = v; return this; }
    /** {@return the maximum admitted publication tasks} */
    public int getMaxConcurrentPublishes() { return maxConcurrentPublishes; }
    /**
     * Sets the cap on admitted publication tasks.
     * @param v positive limit
     * @return this policy
     * @throws IllegalArgumentException if the limit is outside the permitted range
     */
    public SnapshotPolicy setMaxConcurrentPublishes(int v) { positive(v); maxConcurrentPublishes = v; return this; }
    /** {@return the maximum milliseconds allowed for publication including worker wait} */
    public int getMaxPublishMillis() { return maxPublishMillis; }
    /**
     * Sets the cap on milliseconds allowed for publication including worker wait.
     * @param v positive limit
     * @return this policy
     * @throws IllegalArgumentException if the limit is outside the permitted range
     */
    public SnapshotPolicy setMaxPublishMillis(int v) { positive(v); maxPublishMillis = v; return this; }
    private static void positive(long v) { if (v <= 0) throw new IllegalArgumentException("Snapshot limit must be positive"); }
    /** {@return an independent policy with the same configuration} */
    public SnapshotPolicy copy() {
        return new SnapshotPolicy().setEnabled(enabled).setMaxRows(maxRows).setMaxSerializedBytes(maxSerializedBytes)
            .setMaxSnapshotBytes(maxSnapshotBytes).setMaxTotalBytes(maxTotalBytes).setMaxSnapshots(maxSnapshots)
            .setMaxConcurrentPublishes(maxConcurrentPublishes).setMaxPublishMillis(maxPublishMillis);
    }
}
