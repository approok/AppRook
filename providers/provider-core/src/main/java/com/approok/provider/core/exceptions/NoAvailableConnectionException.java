package com.approok.provider.core.exceptions;



/**
 * Checked failure descriptor for an exhausted connection pool. It retains the pool size
 * and the retry settings supplied by the caller.
 */
public class NoAvailableConnectionException extends Exception {

	private final static String DEFAULT_MESSAGE ="No available connections !";
	
	/** Number of connections in the pool. */
	private int poolSize;
	/** Number of retry attempts. */
	private int retriesCount;
	/** Delay between retry attempts in milliseconds. */
	private long retriesDelay;

	private static final long serialVersionUID = -7509881603205252944L;

	/**
	 * Records a failed acquisition with a caller-supplied message.
	 *
	 * @param message failure message
	 * @param poolSize pool size at failure
	 * @param retriesCount retry count associated with the acquisition
	 * @param retriesDelay retry delay in milliseconds
	 */
	public NoAvailableConnectionException(String message,int poolSize, int retriesCount, long retriesDelay) {
		super(message);
		this.poolSize = poolSize;
		this.retriesCount = retriesCount;
		this.retriesDelay = retriesDelay;
	}
	
	/**
	 * Records a failed acquisition with the default message.
	 *
	 * @param poolSize pool size at failure
	 * @param retriesCount retry count associated with the acquisition
	 * @param retriesDelay retry delay in milliseconds
	 */
	public NoAvailableConnectionException(int poolSize, int retriesCount, long retriesDelay) {
		super(DEFAULT_MESSAGE);
		this.poolSize = poolSize;
		this.retriesCount = retriesCount;
		this.retriesDelay = retriesDelay;
	}

	/** {@return the number of connections in the pool} */
	public int getPoolSize() {
		return poolSize;
	}

	/**
	 * Sets the number of connections in the pool.
	 *
	 * @param poolSize number of connections in the pool
	 */
	public void setPoolSize(int poolSize) {
		this.poolSize = poolSize;
	}

	/** {@return the number of retry attempts} */
	public int getRetriesCount() {
		return retriesCount;
	}

	/**
	 * Sets the number of retry attempts.
	 *
	 * @param retriesCount number of retry attempts
	 */
	public void setRetriesCount(int retriesCount) {
		this.retriesCount = retriesCount;
	}

	/** {@return the delay between retry attempts in milliseconds} */
	public long getRetriesDelay() {
		return retriesDelay;
	}

	/**
	 * Sets the delay between retry attempts in milliseconds.
	 *
	 * @param retriesDelay delay between retry attempts in milliseconds
	 */
	public void setRetriesDelay(long retriesDelay) {
		this.retriesDelay = retriesDelay;
	}

}
