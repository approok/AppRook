package com.approok.cache;

import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;

/**
 * Sets cache placement, capacity and overflow policy for a queue cache.
 * A maximum of minus one disables the capacity check.
 * @param <V> stored value type
 * @author muharrem ugurelli
 */
public class QueueCacheConfig< V> extends CacheConfig< V> {

	private static final long serialVersionUID = -1884605010116742089L;

	/** Default mode. */
	private QueueCapacityMode DEFAULT_MODE = QueueCapacityMode.ACCEPT_NEW;

	/** Default maximum size. */
	public static long DEFAULT_MAX_SIZE = 1000;

	/**
	 * The mode of accepting new entry into the queue
	 */

	protected QueueCapacityMode queueSizeMode = DEFAULT_MODE;

	/**
	 * The maximum number of entry in the queue
	 */
	protected long maxSize = DEFAULT_MAX_SIZE;

	/**
	 * Number of put operations
	 */
	protected long ops = 0;

	/** Creates a queue cache configuration with its default settings. */
	public QueueCacheConfig() {
	}

	/**
	 * Creates a queue cache configuration with the supplied name.
	 *
	 * @param name name
	 */
	public QueueCacheConfig(String name) {
		super(name);
	}

	/**
	 * Creates a queue cache configuration with the supplied name, policy applied when the queue is full and maximum size.
	 *
	 * @param name name
	 * @param queueSizeMode policy applied when the queue is full
	 * @param maxSize maximum size for this operation
	 */
	public QueueCacheConfig(String name, QueueCapacityMode queueSizeMode, long maxSize) {
		super(name);
		this.setMaxSize(maxSize);
		this.setQueueSizeMode(queueSizeMode);
	}

	/** {@return capacity in entries, or minus one for unlimited size} */
	public long getMaxSize() {
		return maxSize;
	}

	/**
	 * Configures the maximum before the queue applies its overflow policy.
	 * @param maxSize entry limit, or minus one for no limit
	 * @return this configuration
	 */
	public QueueCacheConfig< V> setMaxSize(long maxSize) {
		this.maxSize = maxSize;
		return this;
	}

	/** {@return policy selected for puts made while the queue is full} */
	public QueueCapacityMode getQueueSizeMode() {
		return queueSizeMode;
	}

	/**
	 * Sets the overflow policy used for future queue puts.
	 * @param queueSizeMode policy applied when full
	 * @return this configuration
	 */
	public QueueCacheConfig< V> setQueueSizeMode(QueueCapacityMode queueSizeMode) {
		this.queueSizeMode = queueSizeMode;
		return this;
	}

	@Override
	public QueueCacheConfig< V> setName(String name) {
		return (QueueCacheConfig< V>) super.setName(name);
	}

	@Override
	public QueueCacheConfig< V> setCacheMode(CacheMode cacheMode) {
		return (QueueCacheConfig< V>) super.setCacheMode(cacheMode);
	}

}
