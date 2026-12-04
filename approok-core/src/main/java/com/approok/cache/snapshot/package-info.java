/**
 * Types used to publish and count immutable views on one target node. Enable storage
 * with {@link com.approok.cache.snapshot.SnapshotPolicy} before deployment. Use
 * {@link com.approok.cache.CacheSnapshots} to begin a load, publish the complete rows,
 * query the returned ready handle and invalidate the ticket when finished.
 * {@snippet :
 * import com.approok.cache.snapshot.SnapshotPolicy;
 * import com.approok.core.app.AppRookConfig;
 *
 * static void enableSnapshots(AppRookConfig config) {
 *     config.setCacheSnapshotPolicy(new SnapshotPolicy().setEnabled(true).setMaxRows(10_000));
 * }
 * }
 */
package com.approok.cache.snapshot;
