package com.approok.provider.core.nosql;



import com.approok.provider.core.sql.AbstractConnectionPool;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Defines the acquisition and release hooks for driver-specific handles.
 * @param <T> driver connection type
 */
public abstract class NoSQLConnectionPool<T extends Object> extends AbstractConnectionPool<T> {

	/** Creates a no SQL connection pool with default field values. */
	public NoSQLConnectionPool() {
	}

	private NoSQLConnectionOptions connectionOptions;

	/**
	 * Creates a driver connection through the backend implementation.
	 * @return connection handle
	 * @throws Exception if the backend cannot create it
	 */
	public abstract T createConnection() throws Exception;

	/** {@return the settings for opening a connection} */
	public NoSQLConnectionOptions getConnectionOptions() {
		return connectionOptions;
	}

	/**
	 * Sets the settings for opening a connection.
	 *
	 * @param connectionOptions settings for opening a connection
	 * @return this no SQL connection pool
	 */
	public NoSQLConnectionPool<?> setConnectionOptions(NoSQLConnectionOptions connectionOptions) {
		this.connectionOptions = connectionOptions;
		return this;
	}
	
	/**
	 * Relinquishes a driver handle.
	 * @param connection connection to release
	 */
	public abstract void releaseConnection(T connection) ;
	

	public void getConnection(boolean autoCommit, Handler<AsyncResult<T>> handler) {
		getConnection(handler);
		
	}


}
