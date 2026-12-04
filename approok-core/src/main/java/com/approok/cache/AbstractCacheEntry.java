package com.approok.cache;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;

import java.io.Serializable;
import java.util.Map;


/**
 * Abstract Map.Entry implementation for Cache.Entry
 *
 * @author Muharem Ugurelli
 *
 * @param <K> key type
 * @param <V> cached or stored value type
 */

public class AbstractCacheEntry<K, V> implements Map.Entry<K, V>, Serializable {

	private static final long serialVersionUID = 1L;
	/** Key. */
	private final K key;
	/** Value. */
	private final V value;

	AbstractCacheEntry(K key, V value) {
		this.key = key;
		this.value = value;
	}

	/**
	 * Serializes this cache entry for transport.
	 *
	 * @return buffer containing the encoded entry
	 */
	public Buffer toBuffer() {
		try {
			return Json.encodeToBuffer(this);
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	@Override
	public K getKey() {
		return key;
	}

	@Override
	public V getValue() {
		return value;
	}

	@Override
	public V setValue(V value) {
		throw new UnsupportedOperationException("read-only");
	}

}
