package com.approok.cache;

/** Indicates that an operation requires a cache store node and none is available. */
public class NoStoreNodeException extends Exception {

	private static final long serialVersionUID = 1L;
	
	/**
	 * Records the failure with the supplied cache name.
	 *
	 * @param cacheName registered cache name
	 */
	public NoStoreNodeException(String cacheName) {
		super("No sotore node for the cache -> "+cacheName);
	}

}
