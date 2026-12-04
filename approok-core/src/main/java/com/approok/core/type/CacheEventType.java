package com.approok.core.type;

/** Identifies the operation represented by a cache entry change notification. */
public enum CacheEventType {

	/**
	 * An event type indicating that the cache entry was created.
	 */
	CREATED,

	/**
	 * An event type indicating that the cache entry was updated. i.e. a previous
	 * mapping existed
	 */
	UPDATED,

	/**
	 * An event type indicating that the cache entry was removed.
	 */
	REMOVED,

	/**
	 * An event type indicating that the cache entry has expired.
	 */
	EXPIRED,
	
	/** Indicates disposal of the cache or its entries. */

	DISPOSED
}
