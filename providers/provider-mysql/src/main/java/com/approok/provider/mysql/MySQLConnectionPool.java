package com.approok.provider.mysql;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import com.approok.core.Context;
import com.approok.provider.core.sql.SQLConnectionOptions;
import com.approok.provider.core.sql.SQLConnectionPool;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Owns and reuses physical MySQL JDBC connections. Return leased connections
 * to this pool when finished, then close the pool during application shutdown.
 */
public class MySQLConnectionPool extends SQLConnectionPool {

	/**
	 * Creates a MySQL pool attached to the runtime context.
	 *
	 * @param context context used by asynchronous connection operations
	 */
	public MySQLConnectionPool(Context context) {
		super(context);
	}

	/**
	 * Creates a MySQL pool with the supplied capacity and prefill policy.
	 *
	 * @param context hosting AppRook context
	 * @param sqlConnectionOptions settings used to open JDBC connections
	 * @param poolSize maximum pooled connection count
	 * @param preInitialize whether to prefill the pool during initialization
	 */
	public MySQLConnectionPool(Context context, SQLConnectionOptions sqlConnectionOptions, int poolSize,
			boolean preInitialize) {
		super(context, sqlConnectionOptions, poolSize, preInitialize);
	}

	/**
	 * Creates a MySQL pool with a configured capacity, prefill policy and retry settings.
	 *
	 * @param context hosting AppRook context
	 * @param sqlConnectionOptions settings used to open JDBC connections
	 * @param poolSize maximum pooled connection count
	 * @param preInitialize whether to prefill the pool during initialization
	 * @param retriesCount maximum acquisition attempts
	 * @param retriesDelay delay between acquisition attempts in milliseconds
	 */
	public MySQLConnectionPool(Context context, SQLConnectionOptions sqlConnectionOptions, int poolSize,
			boolean preInitialize, int retriesCount, int retriesDelay) {
		super(context, sqlConnectionOptions, poolSize, preInitialize, retriesCount, retriesDelay);
	}

	/** {@inheritDoc} */
	@Override
	public void getConnection(Handler<AsyncResult<Connection>> handler) {
		super.getConnection(handler);
	}

	/** {@inheritDoc} */
	@Override
	public void getConnection(boolean autoCommit, Handler<AsyncResult<Connection>> handler) {
		super.getConnection(autoCommit, handler);

	}

	/**
	 * Opens a physical MySQL JDBC connection.
	 * @return connection for allocation by the pool
	 * @throws ClassNotFoundException if the required JDBC driver cannot be loaded
	 * @throws SQLException if the driver cannot establish the connection
	 */
	@Override
	public Connection createConnection() throws ClassNotFoundException, SQLException {

		Class.forName("com.mysql.cj.jdbc.Driver");
		
		Connection conn = DriverManager.getConnection(getSqlConnectionOptions().getConnectionURL(),
				getSqlConnectionOptions().getConfigurationProperties());
		return conn;

	}

	@Override
	public MySQLConnectionOptions getSqlConnectionOptions() {
		return (MySQLConnectionOptions) super.getSqlConnectionOptions();
	}

}
