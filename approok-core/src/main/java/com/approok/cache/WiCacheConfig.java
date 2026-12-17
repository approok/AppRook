package com.approok.cache;

import com.approok.core.type.CacheMode;

import java.io.Serializable;

/**
 * Shared configuration contract for typed cache implementations.
 *
 * @param <V> the value type
 * @deprecated Since 1.0.0, use {@link AppRookCacheConfig} to read cache settings.
 *             Existing implementations and APIs using this interface remain supported throughout 1.x.
 */
@Deprecated(since = "1.0.0", forRemoval = false)
public interface WiCacheConfig<V> extends Serializable, AppRookCacheConfig<V> {

    @Override
    default CacheReplicationConfig getReplication() {
        return AppRookCacheConfig.super.getReplication();
    }

    @Override
    CacheGroup getCacheGroup();

    @Override
    CacheGroup getStoreGroup();

    @Override
    CacheMode getCacheMode();

    @Override
    String getName();
}
