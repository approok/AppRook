package com.approok.provider.postgresql;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

import com.approok.core.Context;
import com.approok.provider.core.sql.SQLConnectionOptions;
import com.approok.provider.core.sql.SQLConnectionPool;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Owns and reuses physical PostgreSQL JDBC connections. Return leased connections
 * to this pool when finished, then close the pool during application shutdown.
 */
public class PgSQLConnectionPool extends SQLConnectionPool {

	/**
	 * Creates a PostgreSQL pool attached to the runtime context.
	 *
	 * @param context context used by asynchronous connection operations
	 */
	public PgSQLConnectionPool(Context context) {
		super(context);
	}

	/**
	 * Creates a PostgreSQL pool with the supplied capacity and prefill policy.
	 *
	 * @param context hosting AppRook context
	 * @param sqlConnectionOptions settings used to open JDBC connections
	 * @param poolSize maximum pooled connection count
	 * @param preInitialize whether to prefill the pool during initialization
	 */
	public PgSQLConnectionPool(Context context, SQLConnectionOptions sqlConnectionOptions, int poolSize,
			boolean preInitialize) {
		super(context, sqlConnectionOptions, poolSize, preInitialize);
	}

	/**
	 * Creates a PostgreSQL pool with a configured capacity, prefill policy and retry settings.
	 *
	 * @param context hosting AppRook context
	 * @param sqlConnectionOptions settings used to open JDBC connections
	 * @param poolSize maximum pooled connection count
	 * @param preInitialize whether to prefill the pool during initialization
	 * @param retriesCount maximum acquisition attempts
	 * @param retriesDelay delay between acquisition attempts in milliseconds
	 */
	public PgSQLConnectionPool(Context context, SQLConnectionOptions sqlConnectionOptions, int poolSize,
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
	 * Opens a physical PostgreSQL JDBC connection.
	 * @return connection for allocation by the pool
	 * @throws ClassNotFoundException if the required JDBC driver cannot be loaded
	 * @throws SQLException if the driver cannot establish the connection
	 */
	@Override
	public Connection createConnection() throws ClassNotFoundException, SQLException {

		Class.forName("org.postgresql.Driver");

		Connection conn = DriverManager.getConnection(getSqlConnectionOptions().getConnectionURL(),
				getSqlConnectionOptions().getConfigurationProperties());
		return conn;

	}

	@Override
	public PgSQLConnectionOptions getSqlConnectionOptions() {
		return (PgSQLConnectionOptions) super.getSqlConnectionOptions();
	}

}
