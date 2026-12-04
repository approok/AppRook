package com.approok.provider.couchbase;

import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.ClusterOptions;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.provider.core.nosql.NoSQLConnectionPool;


/**
 * Lazily opens one Couchbase SDK cluster and reuses its reference. Release disconnects
 * the shared cluster. Keep it active while bucket or collection handles are in use.
 */
public class CouchBaseConenctionPool extends NoSQLConnectionPool<Cluster> implements AutoCloseable {

	/** Creates a couch base conenction pool with default field values. */
	public CouchBaseConenctionPool() {
	}

	private Cluster cluster;
	private boolean closed;

	/**
	 * Attempts to acquire the SDK cluster.
	 * @param handler receives the cluster or the initialization failure
	 */
	@Override
	public void getConnection(Handler<AsyncResult<Cluster>> handler) {
		Cluster acquired;
		try {
			acquired = createConnection();
		} catch (Exception error) {
			handler.handle(Future.failedFuture(error));
			return;
		}
		handler.handle(Future.succeededFuture(acquired));
	}

	@Override
	public void initConnections() {

	}

	/**
	 * Connects using the configured host, credentials and SDK environment when there is
	 * no cached cluster reference.
	 * @return cached or newly connected SDK cluster
	 * @throws Exception if cluster initialization fails
	 */
	@Override
	public synchronized Cluster createConnection() throws Exception {
		if (closed) {
			throw new IllegalStateException("Couchbase connection pool is closed");
		}
		if (cluster == null) {
			CouchBaseConnectionOptions options = getConnectionOptions();
			ClusterOptions driverOptions = ClusterOptions.clusterOptions(options.getUser(), options.getPassword());
			if (options.getClusterEnvironment() != null) {
				driverOptions.environment(options.getClusterEnvironment());
			}
			cluster = connectCluster(options.driverConnectionString(), driverOptions);
		}
		return cluster;
	}

	Cluster connectCluster(String connectionString, ClusterOptions options) {
		return Cluster.connect(connectionString, options);
	}

	@Override
	public CouchBaseConnectionOptions getConnectionOptions() {
		return (CouchBaseConnectionOptions) super.getConnectionOptions();
	}

	/**
	 * Disconnects the pool's shared cluster.
	 * @param connection cluster handle associated with the pool
	 */
	@Override
	public void releaseConnection(Cluster connection) {
		synchronized (this) {
			if (connection == null || connection != cluster) {
				return;
			}
			cluster = null;
		}
		connection.disconnect();
	}

	/** Permanently closes this pool and disconnects its current cluster. */
	@Override
	public void close() {
		Cluster current;
		synchronized (this) {
			closed = true;
			current = cluster;
			cluster = null;
		}
		if (current != null) {
			current.disconnect();
		}
	}

}
