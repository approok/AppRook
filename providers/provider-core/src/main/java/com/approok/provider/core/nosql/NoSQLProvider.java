package com.approok.provider.core.nosql;

import java.time.format.DateTimeFormatter;


import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.DataSourceProvider;

/**
 * Base provider exposing driver-specific connections and a configured NoSQL pool.
 * Follow the concrete implementation's acquisition and release contract.
 * @param <T> driver connection type
 */
public abstract class NoSQLProvider<T> implements DataSourceProvider {

	/** Creates a no SQL provider with default field values. */
	public NoSQLProvider() {
	}

	private Context context;
	private NoSQLConnectionPool<?> noSQLConnectionPool;

	/** Millisecond convertion factor. */
	protected long MILLISECOND_CONVERTION_FACTOR = 1000000;

	DateTimeFormatter dateTimeFormatter = DateTimeFormatter.ofPattern("YYYY-MM-dd HH:mm:ss");

	/**
	 * Requests a provider-specific driver handle.
	 * @param handler accepts a handle or a failed outcome
	 */
	public abstract void getConnection(Handler<AsyncResult<T>> handler) ;
	
	public Context getContext() {
		return context;
	}

	public void setContext(Context context) {
		this.context = context;

	}

	/** {@return the no SQL connection pool} */
	public NoSQLConnectionPool<?> getConnectionPool() {
		return noSQLConnectionPool;
	}

	/**
	 * Returns a connection according to the provider's resource rules.
	 * @param connection driver handle to release
	 */
	public abstract void releaseConnection(T connection);

	/**
	 * Sets the no SQL connection pool.
	 *
	 * @param noSQLConnectionPool new no SQL connection pool
	 */
	public void setNoSQLConnectionPool(NoSQLConnectionPool<?> noSQLConnectionPool) {
		this.noSQLConnectionPool = noSQLConnectionPool;
	}

}
