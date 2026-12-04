package com.approok.provider.yugabytedb;

import java.sql.Connection;
import java.sql.SQLException;

import com.approok.core.Context;
import com.approok.provider.core.sql.SQLConnectionOptions;
import com.approok.provider.core.sql.SQLConnectionPool;
import com.yugabyte.ysql.YBClusterAwareDataSource;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Owns and reuses physical YugabyteDB YSQL JDBC connections. Return leased connections
 * to this pool when finished, then close the pool during application shutdown.
 */
public class YgSQLConnectionPool extends SQLConnectionPool {

	/**
	 * Creates a YugabyteDB pool attached to the runtime context.
	 *
	 * @param context context used by asynchronous connection operations
	 */
	public YgSQLConnectionPool(Context context) {
		super(context);
	}

	/**
	 * Creates a YugabyteDB pool with the supplied capacity and prefill policy.
	 *
	 * @param context hosting AppRook context
	 * @param sqlConnectionOptions settings used to open JDBC connections
	 * @param poolSize maximum pooled connection count
	 * @param preInitialize whether to prefill the pool during initialization
	 */
	public YgSQLConnectionPool(Context context, SQLConnectionOptions sqlConnectionOptions, int poolSize,
			boolean preInitialize) {
		super(context, sqlConnectionOptions, poolSize, preInitialize);
	}

	/**
	 * Creates a YugabyteDB pool with a configured capacity, prefill policy and retry settings.
	 *
	 * @param context hosting AppRook context
	 * @param sqlConnectionOptions settings used to open JDBC connections
	 * @param poolSize maximum pooled connection count
	 * @param preInitialize whether to prefill the pool during initialization
	 * @param retriesCount maximum acquisition attempts
	 * @param retriesDelay delay between acquisition attempts in milliseconds
	 */
	public YgSQLConnectionPool(Context context, SQLConnectionOptions sqlConnectionOptions, int poolSize,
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
	 * Opens a physical YugabyteDB YSQL JDBC connection.
	 * @return connection for allocation by the pool
	 * @throws ClassNotFoundException if the required JDBC driver cannot be loaded
	 * @throws SQLException if the driver cannot establish the connection
	 */
	@Override
	public Connection createConnection() throws ClassNotFoundException, SQLException {
		return createDataSource().getConnection();
	}

	YBClusterAwareDataSource createDataSource() throws SQLException {
		YgSQLConnectionOptions options = getSqlConnectionOptions();
		YBClusterAwareDataSource ds = new YBClusterAwareDataSource();

		// Set the connection URL
		ds.setUrl(options.getConnectionURL());
		// Set user and password
		ds.setUser(options.getUser());
		ds.setPassword(options.getPassword());

		// Set SSL properties
		ds.setSsl(options.isSsl());
		if (options.isSsl()) {
			ds.setSslfactory(options.getSslFactory());
			ds.setSslMode(options.getSslMode() == null ? null : options.getSslMode().value);
			ds.setSslCert(options.getSslCert());
			ds.setSslKey(options.getSslKey());
			ds.setSslRootCert(options.getSslRootCert());
			ds.setSslHostnameVerifier(options.getSslHostNameVerifier());
			ds.setSslPasswordCallback(options.getSslPasswordCallback());
			ds.setSslPassword(options.getSslPassword());
		}

		// Set connection properties
		ds.setConnectTimeout(options.getConnectTimeOut());
		ds.setSocketTimeout(options.getSocketTimeout());
		ds.setTcpKeepAlive(options.isTcpKeepAlive());
		ds.setLoadBalance(Boolean.toString(options.isLoadBalance()));
		if (options.getAdditionalEndpoints() != null && !options.getAdditionalEndpoints().isBlank()) {
			ds.setAdditionalEndpoints(options.getAdditionalEndpoints());
		}
		if (options.getGeoLocations() != null && !options.getGeoLocations().isBlank()) {
			ds.setTopologyKeys(options.getGeoLocations());
		}

		return ds;

	}

	@Override
	public YgSQLConnectionOptions getSqlConnectionOptions() {
		return (YgSQLConnectionOptions) super.getSqlConnectionOptions();
	}

	@Override
	public void releaseConnection(Connection connection) {
		super.releaseConnection(connection);
	}

}
