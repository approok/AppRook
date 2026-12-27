package com.approok.log.store;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.function.Consumer;

import com.couchbase.client.core.error.CasMismatchException;
import com.couchbase.client.core.error.RequestCanceledException;
import com.couchbase.client.core.error.ServiceNotAvailableException;
import com.couchbase.client.core.error.TemporaryFailureException;
import com.couchbase.client.core.error.TimeoutException;
import com.couchbase.client.core.service.ServiceType;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.diagnostics.WaitUntilReadyOptions;
import com.couchbase.client.java.query.QueryOptions;
import com.couchbase.client.java.query.QueryResult;
import com.approok.cache.SystemCache;
import com.approok.cache.AppRookCache;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.LogLevel;
import com.approok.core.type.SystemLock;
import com.approok.log.config.LoggerConfig;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.DataSourceProvider;
import com.approok.provider.core.nosql.NoSQLConnectionOptions;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.couchbase.CouchBaseConenctionPool;
import com.approok.provider.couchbase.CouchBaseConnectionOptions;
import com.approok.provider.couchbase.CouchBaseProvider;

import io.netty.util.concurrent.EventExecutor;

/**
 * Persists log documents in the bucket configured by Couchbase connection options.
 * Initialize the connection before submitting or querying logs.
 */
public class CouchBaseLogStoreProvider extends AbstractLogStoreProvider
		implements AcknowledgingLogStoreProvider, AutoCloseable {

	private static final int MAX_PENDING_READS = 32;

	private final EventExecutor storageWorker;
	private final Semaphore readSlots = new Semaphore(MAX_PENDING_READS);
	private final Semaphore writeSlot = new Semaphore(1);
	private volatile String dbName;
	private volatile Cluster dataSource;
	private CouchBaseConenctionPool connectionPool;
	private CouchBaseConenctionPool connectingPool;
	private volatile boolean closed;

	/**
	 * Creates a Couchbase log store before connection initialization.
	 *
	 * @param context application context used to schedule work
	 * @param loggerConfig settings including Couchbase options and bucket name
	 */
	public CouchBaseLogStoreProvider(Context context, LoggerConfig loggerConfig) {
		super(context, loggerConfig);
		// Keep log reads and writes ordered after their dispatch from the context.
		storageWorker = context == null ? null : context.getWorkerEventLoopGroup().next();
	}

	@Override
	public void initConnection(Handler<AsyncResult<DataSourceProvider>> handler) {
		Context context = getContext();
		if (context == null) {
			connect(handler);
			return;
		}
		try {
			context.runOnWorker(ignored -> connect(result -> {
				try {
					context.runOnContext(rc -> {
						if (result.succeeded() && closed) {
							handler.handle(Future.failedFuture("Couchbase log store closed during initialization"));
						} else {
							handler.handle(result);
						}
					});
				} catch (RejectedExecutionException error) {
					if (result.succeeded()) {
						try {
							close();
						} catch (RuntimeException cleanup) {
							error.addSuppressed(cleanup);
						}
					} else {
						error.addSuppressed(result.cause());
					}
					handler.handle(Future.failedFuture(error));
				}
			}));
		} catch (RejectedExecutionException error) {
			handler.handle(Future.failedFuture(error));
		}
	}

	private void connect(Handler<AsyncResult<DataSourceProvider>> handler) {
		var options = (NoSQLConnectionOptions) getLoggerConfig().getDataProviderConnectionOptions();
		var pool = new CouchBaseConenctionPool();
		pool.setConnectionOptions(options);
		if (!beginConnection(pool)) {
			handler.handle(Future.failedFuture("Couchbase log store is closed or already connecting"));
			return;
		}
		var built = Promise.<CouchBaseProvider>promise();
		try {
			DataSourceProviderBuilder.noSqlProvider().setContext(getContext()).setConnectionType(ConnectionType.CouchBase)
					.setNoSQLConnectionPool(pool).build(result -> {
						if (result.succeeded()) {
							built.tryComplete((CouchBaseProvider) result.result());
						} else {
							built.tryFail(result.cause());
						}
					});
		} catch (RuntimeException error) {
			built.tryFail(error);
		}
		built.onComplete(result -> {
			if (result.failed()) {
				failConnection(pool, result.cause(), handler);
				return;
			}
			CouchBaseProvider provider = result.result();
			provider.getConnection(acquired -> {
				if (acquired.failed()) {
					failConnection(pool, acquired.cause(), handler);
					return;
				}
				Cluster cluster = acquired.result();
				try {
					cluster.waitUntilReady(cluster.environment().timeoutConfig().connectTimeout(),
							WaitUntilReadyOptions.waitUntilReadyOptions().serviceTypes(ServiceType.QUERY));
				} catch (RuntimeException error) {
					failConnection(pool, error, handler);
					return;
				}
				finishConnection(pool, provider, cluster, options.getDatabase(), handler);
			});
		});
	}

	private synchronized boolean beginConnection(CouchBaseConenctionPool pool) {
		if (closed || connectingPool != null) {
			return false;
		}
		connectingPool = pool;
		return true;
	}

	private void finishConnection(CouchBaseConenctionPool pool, DataSourceProvider provider, Cluster cluster,
			String database, Handler<AsyncResult<DataSourceProvider>> handler) {
		CouchBaseConenctionPool previous = null;
		boolean installed;
		synchronized (this) {
			installed = connectingPool == pool;
			if (installed) {
				connectingPool = null;
				previous = connectionPool;
				connectionPool = pool;
				setDbName(database);
				setDataSource(cluster);
			}
		}
		if (!installed) {
			handler.handle(Future.failedFuture("Couchbase log store closed during initialization"));
			return;
		}
		if (previous != null) {
			try {
				previous.close();
			} catch (RuntimeException error) {
				handler.handle(Future.failedFuture(error));
				return;
			}
		}
		handler.handle(Future.succeededFuture(provider));
	}

	private void failConnection(CouchBaseConenctionPool pool, Throwable error,
			Handler<AsyncResult<DataSourceProvider>> handler) {
		synchronized (this) {
			if (connectingPool == pool) {
				connectingPool = null;
			}
		}
		try {
			pool.close();
		} catch (RuntimeException cleanup) {
			if (error != cleanup) error.addSuppressed(cleanup);
		}
		handler.handle(Future.failedFuture(error));
	}

	/** Closes the pools owned by this store, including a connection still being initialized. */
	@Override
	public synchronized void close() {
		closed = true;
		CouchBaseConenctionPool active = connectionPool;
		CouchBaseConenctionPool connecting = connectingPool;
		connectionPool = null;
		connectingPool = null;
		try {
			if (connecting != null) connecting.close();
		} finally {
			if (active != null) active.close();
		}
	}

	/**
	 * {@inheritDoc}
	 * <p>Couchbase uses inclusive time bounds and SQL++ pattern matching for source and content.
	 * Query and admission failures are reported through the handler.</p>
	 */
	@Override
	public void fetchLogs(List<LogLevel> levels, String trackingId, String source, String content, List<Long> dates,
			int size, Handler<AsyncResult<JsonArray>> handler) {
		if (closed) {
			replyOnContext(closedRead(), handler);
			return;
		}
		if (!readSlots.tryAcquire()) {
			replyOnContext(Future.failedFuture(new RejectedExecutionException("Couchbase log read limit reached")), handler);
			return;
		}
		Handler<AsyncResult<JsonArray>> complete = result -> {
			readSlots.release();
			handler.handle(result);
		};
		runStorage(() -> replyOnContext(readLogs(levels, trackingId, source, content, dates, size), complete),
				error -> complete.handle(Future.failedFuture(error)));
	}

	private void replyOnContext(AsyncResult<JsonArray> result, Handler<AsyncResult<JsonArray>> handler) {
		try {
			getContext().runOnContext(ignored -> handler.handle(result));
		} catch (RejectedExecutionException error) {
			handler.handle(Future.failedFuture(error));
		}
	}

	private AsyncResult<JsonArray> readLogs(List<LogLevel> levels, String trackingId, String source, String content,
			List<Long> dates, int size) {
		if (closed) {
			return closedRead();
		}
		try {
			return Future.succeededFuture(queryLogs(levels, trackingId, source, content, dates, size));
		} catch (RuntimeException error) {
			return Future.failedFuture(error);
		}
	}

	private static AsyncResult<JsonArray> closedRead() {
		return Future.failedFuture(new IllegalStateException("Couchbase log store is closed"));
	}

	private JsonArray queryLogs(List<LogLevel> levels, String trackingId, String source, String content,
			List<Long> dates, int size) {
		String bucket = bucketName();
		StringBuilder query = new StringBuilder("select * from ").append(quoteBucket(bucket)).append(" where 1 = 1");
		var parameters = com.couchbase.client.java.json.JsonObject.create();

		if (trackingId != null) {
			query.append(" and trackingId = $trackingId ");
			parameters.put("trackingId", trackingId);
		}
		if (content != null) {
			query.append(" and message like $message ");
			parameters.put("message", "%" + content + "%");
		}
		if (source != null) {
			query.append(" and ( sourceName like $source1  or sourceHost like $source2 ) ");
			parameters.put("source1", "%" + source + "%");
			parameters.put("source2", "%" + source + "%");
		}
		if (dates.get(0) != -1) {
			query.append(" and timeStamp >= $time1 ");
			parameters.put("time1", dates.get(0));
		}
		if (dates.get(1) != -1) {
			query.append(" and timeStamp <= $time2 ");
			parameters.put("time2", dates.get(1));
		}
		if (levels != null) {
			query.append(" and `logLevel` in $logLevel ");
			parameters.put("logLevel", com.couchbase.client.java.json.JsonArray.from(levels.stream().map(LogLevel::toString).toList()));
		}
		query.append(" order by timeStamp desc limit $size");
		parameters.put("size", size);

		QueryResult queryResult = getDataSource().query(query.toString(), QueryOptions.queryOptions().parameters(parameters));
		JsonArray result = new JsonArray();
		for (com.couchbase.client.java.json.JsonObject row : queryResult.rowsAsObject()) {
			result.add(new JsonObject(row.getObject(bucket).toMap()));
		}
		return result;
	}

	@Override
	public void writeBatch(List<Write> records, Handler<AsyncResult<List<Outcome>>> handler) {
		if (storageWorker == null) {
			handler.handle(Future.failedFuture(new IllegalStateException("Couchbase log store has no storage worker")));
			return;
		}
		if (!writeSlot.tryAcquire()) {
			handler.handle(Future.failedFuture(new RejectedExecutionException("Couchbase log write is still in flight")));
			return;
		}
		runStorage(() -> {
			AsyncResult<List<Outcome>> result;
			try {
				result = Future.succeededFuture(writeRecords(records));
			} catch (RuntimeException failure) {
				result = Future.failedFuture(failure);
			} finally {
				writeSlot.release();
			}
			handler.handle(result);
		}, error -> {
			writeSlot.release();
			handler.handle(Future.failedFuture(error));
		});
	}

	private List<Outcome> writeRecords(List<Write> records) {
		var cluster = getDataSource();
		if (closed || cluster == null) return Collections.nCopies(records.size(), Outcome.REJECTED);
		List<Outcome> results = new ArrayList<>(records.size());
		String query = "MERGE INTO " + quoteBucket(bucketName())
				+ " USING [$entry] AS src ON KEY src.id WHEN NOT MATCHED THEN INSERT src.document";
		for (var entry : records) {
			try {
				var document = com.couchbase.client.java.json.JsonObject.fromJson(entry.document().encode());
				var parameter = com.couchbase.client.java.json.JsonObject.create()
						.put("id", entry.id()).put("document", document);
				cluster.query(query, QueryOptions.queryOptions().parameters(
						com.couchbase.client.java.json.JsonObject.create().put("entry", parameter)));
				results.add(Outcome.STORED);
			} catch (CasMismatchException changedConcurrently) {
				results.add(Outcome.RETRY);
			} catch (TimeoutException | RequestCanceledException | ServiceNotAvailableException | TemporaryFailureException unavailable) {
				// Preserve the remainder for replay instead of waiting on each record during an outage.
				results.addAll(Collections.nCopies(records.size() - results.size(), Outcome.RETRY));
				break;
			} catch (RuntimeException rejectedRecord) {
				results.add(Outcome.REJECTED);
			}
		}
		return results;
	}

	@Override
	public void insertLogs(JsonArray logs) {
		runStorage(() -> writeLogs(logs), error -> {
			error.printStackTrace();
			finishBatch();
		});
	}

	private void writeLogs(JsonArray logs) {
		try {
			if (closed) {
				return;
			}
			String query = "insert into " + quoteBucket(bucketName()) + " (KEY, VALUE) values(?, ?)";
			for (Object value : logs) {
				try {
					getDataSource().query(query, QueryOptions.queryOptions().parameters(
							com.couchbase.client.java.json.JsonArray.from(UUID.randomUUID().toString(),
									com.couchbase.client.java.json.JsonObject.fromJson(((JsonObject) value).encode()))));
				} catch (RuntimeException error) {
					error.printStackTrace();
				}
			}
		} catch (RuntimeException error) {
			error.printStackTrace();
		} finally {
			finishBatch();
		}
	}

	private void finishBatch() {
		try {
			getContext().runOnContext(ignored -> releaseBatch());
		} catch (RejectedExecutionException error) {
			releaseBatch();
		}
	}

	private void releaseBatch() {
		AppRookCache<Boolean> cacheLock = getContext().caching().cache(SystemCache.CACHE_SYSTEM_LOCKS);
		cacheLock.put(SystemLock.LOG_BATCH_OPS, false);
	}

	private void runStorage(Runnable operation, Consumer<RejectedExecutionException> rejected) {
		try {
			getContext().runOnContext(ignored -> {
				try {
					storageWorker.execute(TraceContext.wrap(operation));
				} catch (RejectedExecutionException error) {
					rejected.accept(error);
				}
			});
		} catch (RejectedExecutionException error) {
			rejected.accept(error);
		}
	}

	private String bucketName() {
		return ((CouchBaseConnectionOptions) getLoggerConfig().getDataProviderConnectionOptions()).getBucketName();
	}

	private static String quoteBucket(String name) {
		return "`" + name.replace("`", "``") + "`";
	}

	/** {@return the database name} */
	public String getDbName() {
		return dbName;
	}

	/**
	 * Sets the database name.
	 *
	 * @param dbName database name
	 */
	public void setDbName(String dbName) {
		this.dbName = dbName;
	}

	/**
	 * Returns the active Couchbase cluster reference.
	 *
	 * @return cluster, or {@code null} before connection initialization
	 */
	public Cluster getDataSource() {
		return dataSource;
	}

	/**
	 * Replaces the cluster reference used for scheduled operations.
	 *
	 * @param dataSource cluster to use
	 */
	public void setDataSource(Cluster dataSource) {
		this.dataSource = dataSource;
	}

}
