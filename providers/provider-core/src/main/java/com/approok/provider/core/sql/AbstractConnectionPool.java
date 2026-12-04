package com.approok.provider.core.sql;

import com.approok.core.Context;
import com.approok.provider.core.ConnectionPool;

/**
 * Provides the retry and capacity settings shared by data source pools. Concrete
 * implementations choose how to apply them.
 * @param <T> driver connection type
 * @author Muharrem U�urelli
 */
public abstract class AbstractConnectionPool<T extends Object> implements ConnectionPool<T> {

	/** Creates a connection pool with default field values. */
	public AbstractConnectionPool() {
	}

	private Context context;
	private boolean preInitialize; 
	private int poolSize = 1;

	private int retriesCount = 0;
	private int retriesDelay;

	/**
	 * Tests whether pre initialize is set.
	 *
	 * @return the preInitialize
	 */
	public boolean isPreInitialize() {
		return preInitialize;
	}

	/**
	 * Sets the pre initialize.
	 *
	 * @param preInitialize the preInitialize to set
	 */
	public void setPreInitialize(boolean preInitialize) {
		this.preInitialize = preInitialize;
	}

	/**
	 * Get Retries Delay in milliseconds Retries Delay; is the delay time in
	 * milliseconds for retry Only use if there is no available connection in pool
	 * and {@code getRetriesCount() >0}
	 * 
	 * @return the retriesDelay Default : 0
	 */
	public int getRetriesDelay() {
		return retriesDelay;
	}

	/**
	 * Sets the delay used by pool retries.
	 * @param retriesDelay delay between retries in milliseconds
	 */
	public void setRetriesDelay(int retriesDelay) {
		this.retriesDelay = retriesDelay;
	}

	/**
	 * Get Retries Count Retries Count is the number of retries for case of no
	 * available connection in pool
	 * 
	 * @return the retriesCount
	 */
	public int getRetriesCount() {
		return retriesCount;
	}

	/**
	 * Sets the configured number of acquisition retries.
	 * @param retriesCount number of retries
	 */
	public void setRetriesCount(int retriesCount) {
		this.retriesCount = retriesCount;
	}

	/**
	 * Get maximum number of connection in pool
	 * 
	 * @return the poolSize Default :1
	 */
	public int getPoolSize() {
		return poolSize;
	}

	/**
	 * Set maximum number of Connection in pool
	 * 
	 * @param poolSize the poolSize to set Default :1
	 */
	public void setPoolSize(int poolSize) {
		this.poolSize = poolSize;
	}

	/**
	 * Returns the hosting AppRook context.
	 *
	 *
	 * @return {@link Context}
	 */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

}
