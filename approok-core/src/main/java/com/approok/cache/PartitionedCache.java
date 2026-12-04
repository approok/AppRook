package com.approok.cache;

import com.approok.core.async.Future;

/**
 * Routes asynchronous key operations to the primary of a published map cache partition.
 * @param <V> JSON value type
 */
public final class PartitionedCache<V> {
    private final PartitionData data;
    private final CacheConfig<?> config;
    private final Class<V> valueType;

    PartitionedCache(PartitionData data, CacheConfig<?> config, Class<V> valueType) {
        this.data = data;
        this.config = config;
        this.valueType = valueType;
    }

    /**
     * Writes to the designated primary and waits for durable acknowledgement from every replica.
     * @param key immutable scalar key
     * @param value non-null JSON value
     * @return the supplied value on successful replication
     */
    public Future<V> put(Object key, V value) { return data.put(config, key, value, valueType); }

    /**
     * Reads from the current partition primary.
     * @param key immutable scalar key
     * @return the decoded value or null if the key is absent
     */
    public Future<V> getAsync(Object key) { return data.get(config, key, valueType); }

    /**
     * Retries durable deliveries left pending for a partition, including after restart.
     * @param partition logical partition number
     * @return success once all pending deliveries are acknowledged
     */
    public Future<Void> retryPendingWrites(int partition) { return data.flush(config, partition); }
}
