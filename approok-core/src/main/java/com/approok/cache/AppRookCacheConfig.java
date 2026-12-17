package com.approok.cache;

import com.approok.core.type.CacheMode;

import java.io.Serializable;

/**
 * Read-only view of the settings on an existing cache configuration.
 * Changes to the underlying configuration are visible through this view.
 * A getter may return a mutable settings object.
 *
 * @param <V> the value type
 * @since 1.0.0
 */
public interface AppRookCacheConfig<V> extends Serializable {

    /** {@return the replication settings, with a fresh configuration for each default call} */
    default CacheReplicationConfig getReplication() {
        return new CacheReplicationConfig();
    }

    /** {@return the group that participates in the cache} */
    CacheGroup getCacheGroup();

    /** {@return the group eligible to store entries} */
    CacheGroup getStoreGroup();

    /** {@return the cache placement mode} */
    CacheMode getCacheMode();

    /** {@return the cache name} */
    String getName();
}
