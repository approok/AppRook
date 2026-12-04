package com.approok.cache;

import com.approok.core.type.CacheMode;

import java.io.Serializable;

/**
 * Shared configuration contract for typed cache implementations.
 *
 * @param <V> the value type
 */
public interface WiCacheConfig< V> extends Serializable {

	/** {@return the replication} */
	default CacheReplicationConfig getReplication() { return new CacheReplicationConfig(); }

	/** {@return the group that participates in the cache} */
	public CacheGroup getCacheGroup();
	
	/** {@return the group eligible to store entries} */
	public CacheGroup getStoreGroup();

	/** {@return the cache placement mode} */
	public CacheMode getCacheMode();
	
	/** {@return the name} */
	public String getName();
}
