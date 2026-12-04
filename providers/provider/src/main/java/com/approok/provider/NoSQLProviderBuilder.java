package com.approok.provider;

import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import com.approok.core.Context;
import com.approok.provider.core.nosql.NoSQLConnectionPool;
import com.approok.provider.core.nosql.NoSQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.couchbase.CouchBaseProvider;
import com.approok.provider.mongodb.MongoDbProvider;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/**
 * Assembles a MongoDB, Couchbase or Cassandra provider with a matching driver pool.
 * Cassandra opens its shared driver session asynchronously during build.
 */
public class NoSQLProviderBuilder implements DataSourceProviderBuilder<NoSQLProvider<?>> {

	/** Creates a no SQL provider builder with no entries supplied. */
	public NoSQLProviderBuilder() {
	}

	private Context context;
	private ConnectionType connectionType;
	private NoSQLConnectionPool<?> noSQLConnectionPool;

	/**
	 * Selects a driver adapter and applies the configured pool and context.
	 * @param handler receives the provider on successful configuration
	 * @throws IllegalArgumentException if the selected connection type is unsupported
	 */
	@Override
	public void build(Handler<AsyncResult<NoSQLProvider<?>>> handler) {
		if (getConnectionType() == ConnectionType.Cassandra) {
			CompletionStage<NoSQLProvider<?>> opening;
			try {
				opening = CassandraSupport.open(getContext(), getNoSQLConnectionPool());
			} catch (NoClassDefFoundError error) {
				handler.handle(Future.failedFuture(new IllegalStateException(
						"Cassandra requires the com.approok.provider:provider-cassandra dependency", error)));
				return;
			}
			opening.whenCompleteAsync((provider, error) -> {
				if (error == null) {
					handler.handle(Future.succeededFuture(provider));
				} else {
					handler.handle(Future.failedFuture(error instanceof CompletionException ? error.getCause() : error));
				}
			});
			return;
		}
		NoSQLProvider<?> provider = null;
		switch (getConnectionType()) {
		case MongoDB: {
			try {
				provider = new MongoDbProvider();

			} catch (Exception e) {
				handler.handle(Future.failedFuture(e));
			}
			break;
		}
		case CouchBase: {
			try {
				provider = new CouchBaseProvider();

			} catch (Exception e) {
				handler.handle(Future.failedFuture(e));
			}
			break;
		}
		default:
			throw new IllegalArgumentException("Unexpected value: " + getConnectionType());
		}

		provider.setContext(getContext());
		provider.setNoSQLConnectionPool(getNoSQLConnectionPool());
		getNoSQLConnectionPool().getConnectionOptions().buildURL();
		handler.handle(Future.succeededFuture(provider));

	}

	@Override
	public NoSQLProviderBuilder setContext(Context context) {
		this.context = context;
		return this;
	}

	@Override
	public ConnectionType getConnectionType() {
		return connectionType;
	}

	@Override
	public NoSQLProviderBuilder setConnectionType(ConnectionType connectionType) {
		this.connectionType = connectionType;
		return this;
	}

	@Override
	public Context getContext() {
		return context;
	}

	/** {@return the no SQL connection pool} */
	public NoSQLConnectionPool<?> getNoSQLConnectionPool() {
		return noSQLConnectionPool;
	}

	/**
	 * Supplies a configured pool for the selected backend.
	 * @param noSQLConnectionPool matching pool
	 * @return this builder
	 */
	public NoSQLProviderBuilder setNoSQLConnectionPool(NoSQLConnectionPool<?> noSQLConnectionPool) {
		this.noSQLConnectionPool = noSQLConnectionPool;
		return this;

	}

	private static final class CassandraSupport {
		static CompletionStage<NoSQLProvider<?>> open(Context context, NoSQLConnectionPool<?> configured) {
			Class<com.approok.provider.cassandra.CassandraConnectionPool> poolType =
					com.approok.provider.cassandra.CassandraConnectionPool.class;
			if (!poolType.isInstance(configured)) {
				return CompletableFuture.failedFuture(new IllegalArgumentException("Supply a Cassandra connection pool"));
			}
			var pool = poolType.cast(configured);
			var provider = new com.approok.provider.cassandra.CassandraProvider();
			provider.setContext(context);
			provider.setNoSQLConnectionPool(pool);
			return pool.initializeAsync().thenApply(unused -> provider);
		}
	}

}
