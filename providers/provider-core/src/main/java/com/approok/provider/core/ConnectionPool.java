package com.approok.provider.core;

import java.sql.Connection;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Acquires and releases a provider's driver handles. Implement it for a pool with its own checkout
 * policy, including how callers return handles and how failures are reported.
 *
 * @param <T> connection or driver handle type
 * @author Muharrem U�urelli / Wizadi
 */
public interface ConnectionPool<T extends Object> {

	/**
	 * Acquires a connection with the provider's default settings.
	 * @param handler receives an available handle or a failed outcome
	 */
	public void getConnection(Handler<AsyncResult<T>> handler);

	/**
	 * Acquires a connection with the requested auto-commit mode when supported.
	 * @param autoCommit desired auto-commit state
	 * @param handler receives an available handle or a failed outcome
	 */
	public  void getConnection(boolean autoCommit, Handler<AsyncResult<T>> handler);

	/** Initializes the pool's configured connection resources. */
	public void initConnections();

	/**
	 * Checks whether a JDBC handle may still be used. The default accepts the handle.
	 * @param connection connection to check
	 * @return whether the provider considers it usable
	 */
	default boolean isUsable(Connection connection) {
		return true;
	}

}
