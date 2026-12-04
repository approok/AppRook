package com.approok.core.type;

import com.approok.cache.Cache;

/**
 * Selects the storage topology for a cache. A local cache serves its own node. A replicated
 * cache can use all member nodes as stores. A partitioned cache uses a configured subset of
 * store nodes and distributes copies to that group.
 * @author muharrem ugurelli
 */
public enum CacheMode {

	/** Stores and queries entries on the current node. */
	LOCAL(1), /** Replicates cache data among the eligible cache group. */ REPLICATED(2),/** Stores data on nodes selected by the store group. */ PARTITIONED(3);

	private final int value;
	
	CacheMode(int value) {
		this.value = value;
	}

	/** {@return the numeric identifier assigned to this storage mode} */
	public int getValue() {
		return value;
	}
}
