package com.approok.cache;

import java.io.Serial;

/**
 * Default key and value entry used by a cache.
 *
 * @param <K> the key type
 * @param <V> the value type
 */
public class CacheEntryImpl<K,V> extends AbstractCacheEntry<K, V> {

	@Serial
	private static final long serialVersionUID = 3824666503760430730L;

	CacheEntryImpl(K key, V value) {
		super(key, value);
	}

}
