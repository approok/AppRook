package com.approok.cache;

import com.approok.core.type.CacheEventType;

/**
 * Observes mutations reported by a cache. The cache invokes listeners during its
 * notification path, so keep the callback brief and use it for observation.
 * @param <V> entry value type
 * @author muharrem ugurelli
 */
public interface CacheEntryUpdateListener< V> {

	/**
	 * Receives the values observed around one change.
	 * @param eventType kind of entry change
	 * @param key affected cache key
	 * @param oldVal previous value, possibly null
	 * @param newVal replacement value, possibly null
	 */
	public void onUpdate(CacheEventType eventType, Object key, V oldVal, V newVal);
}
