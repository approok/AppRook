package com.approok.log.store;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.bson.Document;
import org.bson.conversions.Bson;
import org.bson.types.ObjectId;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoException;
import com.mongodb.MongoNodeIsRecoveringException;
import com.mongodb.MongoNotPrimaryException;
import com.mongodb.MongoSocketException;
import com.mongodb.MongoTimeoutException;
import com.mongodb.MongoWriteConcernException;
import com.mongodb.ReadConcern;
import com.mongodb.ReadPreference;
import com.mongodb.WriteConcern;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.BulkWriteOptions;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.InsertOneModel;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.WriteModel;
import com.approok.cache.SystemCache;
import com.approok.cache.AppRookCache;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.LogOutputProvider;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.LogLevel;
import com.approok.core.type.SystemLock;
import com.approok.log.config.LoggerConfig;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.DataSourceProvider;
import com.approok.provider.core.nosql.NoSQLConnectionOptions;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.mongodb.MongoDbConnectionPool;
import com.approok.provider.mongodb.MongoDbProvider;

import io.netty.util.concurrent.EventExecutor;


/**
 * Persists log documents in the configured MongoDB database, in a collection named after the
 * announce address. Initialize the connection before submitting or querying logs.
 */
public class MongoDbLogStoreProvider extends AbstractLogStoreProvider
		implements AcknowledgingLogStoreProvider, AutoCloseable {

	private static final int MAX_PENDING_READS = 32;

	private final EventExecutor storageWorker;
	private final boolean majorityWrites;
	private final Semaphore readSlots = new Semaphore(MAX_PENDING_READS);
	private final Semaphore writeSlot = new Semaphore(1);
	private volatile MongoClient dataSource;
	private String dbName;
	private MongoDbConnectionPool connectionPool;
	private MongoDbConnectionPool connectingPool;
	private volatile boolean closed;
	private final AtomicBoolean logIndexSetupStarted = new AtomicBoolean();

	/**
	 * Creates a MongoDB log store before connection initialization.
	 *
	 * @param context application context used to schedule work
	 * @param loggerConfig settings including MongoDB connection options and collection name
	 */
	public MongoDbLogStoreProvider(Context context, LoggerConfig loggerConfig) {
		super(context, loggerConfig);
		majorityWrites = loggerConfig.isMongoMajorityWrites();
		// Keep submitted writes and reads ordered on the same worker.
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
							handler.handle(Future.failedFuture("MongoDB log store closed during initialization"));
						} else {
							handler.handle(result);
						}
					});
				} catch (RejectedExecutionException error) {
					if (result.succeeded()) {
						try {
							close();
						} catch (RuntimeException closeError) {
							error.addSuppressed(closeError);
						}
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
		String database = options.getDatabase();
		var pool = new MongoDbConnectionPool().setConnectionOptions(options);
		if (!beginConnection(pool)) {
			handler.handle(Future.failedFuture("MongoDB log store is closed or already connecting"));
			return;
		}
		DataSourceProviderBuilder.noSqlProvider().setContext(getContext()).setConnectionType(ConnectionType.MongoDB)
				.setNoSQLConnectionPool(pool).build(built -> {
					if (built.failed()) {
						failConnection(pool, built.cause(), handler);
						return;
					}
					var provider = (MongoDbProvider) built.result();
					provider.getConnection(acquired -> {
						if (acquired.failed()) {
							failConnection(pool, acquired.cause(), handler);
							return;
						}
						MongoClient client = acquired.result();
						try {
							client.getDatabase(database).runCommand(new Document("ping", 1));
						} catch (RuntimeException error) {
							failConnection(pool, error, handler);
							return;
						}
						finishConnection(pool, provider, client, database, handler);
					});
				});
	}

	private synchronized boolean beginConnection(MongoDbConnectionPool pool) {
		if (closed || connectingPool != null) {
			return false;
		}
		connectingPool = pool;
		return true;
	}

	private void finishConnection(MongoDbConnectionPool pool, MongoDbProvider provider, MongoClient client,
			String database, Handler<AsyncResult<DataSourceProvider>> handler) {
		MongoDbConnectionPool previous = null;
		boolean installed;
		synchronized (this) {
			installed = connectingPool == pool;
			if (installed) {
				connectingPool = null;
				previous = connectionPool;
				connectionPool = pool;
				dbName = database;
				setDataSource(client);
			}
		}
		if (!installed) {
			handler.handle(Future.failedFuture("MongoDB log store closed during initialization"));
			return;
		}
		if (previous != null) {
			previous.close();
		}
		handler.handle(Future.succeededFuture(provider));
	}

	private void failConnection(MongoDbConnectionPool pool, Throwable error,
			Handler<AsyncResult<DataSourceProvider>> handler) {
		synchronized (this) {
			if (connectingPool == pool) {
				connectingPool = null;
			}
		}
		try {
			pool.close();
		} catch (RuntimeException closeError) {
			error.addSuppressed(closeError);
		}
		handler.handle(Future.failedFuture(error));
	}

	/** Closes the pools created by this store, including an in-progress connection. */
	@Override
	public void close() {
		MongoDbConnectionPool active;
		MongoDbConnectionPool connecting;
		synchronized (this) {
			closed = true;
			active = connectionPool;
			connecting = connectingPool;
			connectionPool = null;
			connectingPool = null;
		}
		try {
			if (connecting != null) {
				connecting.close();
			}
		} finally {
			if (active != null) {
				active.close();
			}
		}
	}

	/**
	 * {@inheritDoc}
	 * <p>The scheduled write removes the {@code putStore} marker from each submitted object.
	 * Do not modify the batch concurrently with the write.</p>
	 */
	@Override
	public void insertLogs(JsonArray logs) {
		try {
			getContext().runOnContext(ignored -> {
				try {
					MongoCollection<Document> collection = dataSource.getDatabase(dbName)
							.getCollection(getLoggerConfig().getAnnounceAddress());
					List<Document> documents = new ArrayList<>();
					logs.forEach(value -> {
						JsonObject log = (JsonObject) value;
						log.remove("putStore");
						documents.add(new Document(log.toMap()));
					});
					storageWorker.execute(TraceContext.wrap(() -> writeLogs(collection, documents)));
				} catch (RuntimeException error) {
					error.printStackTrace();
					releaseBatch();
				}
			});
		} catch (RejectedExecutionException error) {
			error.printStackTrace();
			releaseBatch();
		}
	}

	@Override
	public void writeBatch(List<Write> records, Handler<AsyncResult<List<Outcome>>> handler) {
		if (storageWorker == null) {
			handler.handle(Future.failedFuture(new IllegalStateException("MongoDB log store has no storage worker")));
			return;
		}
		if (!writeSlot.tryAcquire()) {
			handler.handle(Future.failedFuture(new RejectedExecutionException("MongoDB log write is still in flight")));
			return;
		}
		try {
			storageWorker.execute(TraceContext.wrap(() -> {
				AsyncResult<List<Outcome>> result;
				try {
					result = Future.succeededFuture(writeRecords(records));
				} catch (RuntimeException failure) {
					result = Future.failedFuture(failure);
				} finally {
					writeSlot.release();
				}
				handler.handle(result);
			}));
		} catch (RejectedExecutionException failure) {
			writeSlot.release();
			handler.handle(Future.failedFuture(failure));
		}
	}

	private List<Outcome> writeRecords(List<Write> records) {
		MongoClient client = dataSource;
		if (closed || client == null) return Collections.nCopies(records.size(), Outcome.REJECTED);
		var collection = client.getDatabase(dbName).getCollection(getLoggerConfig().getAnnounceAddress());
		if (majorityWrites) {
			collection = collection.withWriteConcern(WriteConcern.MAJORITY.withWTimeout(4, TimeUnit.SECONDS));
		}
		List<Outcome> results = new ArrayList<>(Collections.nCopies(records.size(), Outcome.REJECTED));
		List<WriteModel<Document>> operations = new ArrayList<>(records.size());
		var positions = new ArrayList<Integer>(records.size());
		for (int index = 0; index < records.size(); index++) {
			var entry = records.get(index);
			try {
				var fields = entry.document();
				var document = new Document(fields.toMap());
				// Audit data can contain AppRook JSON objects, which the BSON codec does not handle.
				if (document.get("data") instanceof JsonObject data) {
					document.put("data", Document.parse(data.encode()));
				}
				document.remove("putStore");
				document.put("_id", documentId(entry.id()));
				operations.add(new InsertOneModel<>(document));
				positions.add(index);
			} catch (RuntimeException invalidDocument) {
				// Keep the rejected position and submit the rest of the batch.
			}
		}
		if (operations.isEmpty()) return results;
		try {
			boolean acknowledged = collection.bulkWrite(operations, new BulkWriteOptions().ordered(false)).wasAcknowledged();
			positions.forEach(index -> results.set(index, acknowledged ? Outcome.STORED : Outcome.RETRY));
		} catch (MongoBulkWriteException failure) {
			Outcome unlisted = failure.getWriteConcernError() == null ? Outcome.STORED : Outcome.RETRY;
			positions.forEach(index -> results.set(index, unlisted));
			var duplicates = new ArrayList<Integer>();
			for (var error : failure.getWriteErrors()) {
				int index = positions.get(error.getIndex());
				if (error.getCategory() == ErrorCategory.DUPLICATE_KEY) {
					duplicates.add(index);
					results.set(index, Outcome.RETRY);
				} else {
					results.set(index, retryableCode(error.getCode()) ? Outcome.RETRY : Outcome.REJECTED);
				}
			}
			if (!duplicates.isEmpty()) confirmExistingIds(collection, records, results, duplicates);
		} catch (MongoException failure) {
			positions.forEach(index -> results.set(index, retryable(failure) ? Outcome.RETRY : Outcome.REJECTED));
		} catch (RuntimeException invalidBatch) {
			// Invalid input that could not be sent remains rejected.
		}
		if (results.contains(Outcome.STORED)) scheduleLogIndexes(collection);
		return results;
	}

	private void confirmExistingIds(MongoCollection<Document> collection, List<Write> records,
			List<Outcome> results, List<Integer> duplicates) {
		// A unique index on any other field can also reject an insert. Confirm the actual log ID.
		// A majority read cannot prove a custom replica tag, a larger numeric quorum or explicit journaling.
		var writeConcern = collection.getWriteConcern();
		var required = writeConcern.getWObject();
		if (Boolean.TRUE.equals(writeConcern.getJournal())
				|| (!Integer.valueOf(1).equals(required) && !"majority".equals(required))) return;
		var ids = duplicates.stream().map(index -> documentId(records.get(index).id())).toList();
		var present = new HashSet<>();
		try {
			collection.withReadPreference(ReadPreference.primary())
					.withReadConcern(ReadConcern.MAJORITY)
					.find(Filters.in("_id", ids)).projection(Projections.include("_id"))
					.forEach(row -> present.add(row.get("_id")));
			for (int index : duplicates) {
				if (present.contains(documentId(records.get(index).id()))) results.set(index, Outcome.STORED);
			}
		} catch (MongoException failure) {
			// Leave ambiguous records eligible for bounded replay.
		}
	}

	private static Object documentId(String id) {
		return ObjectId.isValid(id) && id.equals(id.toLowerCase(Locale.ROOT)) ? new ObjectId(id) : id;
	}

	private static boolean retryable(MongoException failure) {
		return failure instanceof MongoSocketException || failure instanceof MongoTimeoutException
				|| failure instanceof MongoNotPrimaryException || failure instanceof MongoNodeIsRecoveringException
				|| failure instanceof MongoWriteConcernException || failure.hasErrorLabel("RetryableWriteError")
				|| retryableCode(failure.getCode());
	}

	private static boolean retryableCode(int code) {
		// Server codes listed in the MongoDB Retryable Writes specification.
		return switch (code) {
			case 6, 7, 89, 91, 189, 262, 9001, 10107, 11600, 11602, 13435, 13436 -> true;
			default -> false;
		};
	}

	private void scheduleLogIndexes(MongoCollection<Document> collection) {
		if (!logIndexSetupStarted.compareAndSet(false, true)) return;
		Thread.startVirtualThread(TraceContext.wrap(() -> {
			if (closed) return;
			try {
				collection.createIndex(Indexes.ascending("timeStamp"));
				collection.createIndex(Indexes.ascending("trackingId"));
				collection.createIndex(Indexes.ascending("logLevel"));
			} catch (RuntimeException error) {
				if (!closed) error.printStackTrace();
			}
		}));
	}

	private void writeLogs(MongoCollection<Document> collection, List<Document> documents) {
		try {
			collection.insertMany(documents);
			scheduleLogIndexes(collection);
		} catch (RuntimeException error) {
			error.printStackTrace();
		} finally {
			try {
				getContext().runOnContext(ignored -> releaseBatch());
			} catch (RejectedExecutionException error) {
				releaseBatch();
			}
		}
	}

	private void releaseBatch() {
		AppRookCache<Boolean> cacheLock = getContext().caching().cache(SystemCache.CACHE_SYSTEM_LOCKS);
		cacheLock.put(SystemLock.LOG_BATCH_OPS, false);
	}

	/**
	 * {@inheritDoc}
	 * <p>MongoDB uses exclusive time bounds. Source and message name matching uses the backend's
	 * regular-expression semantics. Reads that exceed the pending request limit fail via the handler.</p>
	 */
	@Override
	public void fetchLogs(List<LogLevel> levels, String trackingId, String source, String content, List<Long> dates,
			int size, Handler<AsyncResult<JsonArray>> handler) {
		if (closed) {
			replyOnContext(closedRead(), handler);
			return;
		}
		if (!readSlots.tryAcquire()) {
			replyOnContext(Future.failedFuture(new RejectedExecutionException("MongoDB log read limit reached")), handler);
			return;
		}
		Handler<AsyncResult<JsonArray>> complete = result -> {
			readSlots.release();
			handler.handle(result);
		};
		try {
			getContext().runOnContext(ignored -> {
				try {
					storageWorker.execute(TraceContext.wrap(() -> {
						AsyncResult<JsonArray> result = readLogs(levels, trackingId, source, content, dates, size);
						replyOnContext(result, complete);
					}));
				} catch (RejectedExecutionException error) {
					complete.handle(Future.failedFuture(error));
				}
			});
		} catch (RejectedExecutionException error) {
			complete.handle(Future.failedFuture(error));
		}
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
		return Future.failedFuture(new IllegalStateException("MongoDB log store is closed"));
	}

	private JsonArray queryLogs(List<LogLevel> levels, String trackingId, String source, String content,
			List<Long> dates, int size) {
		JsonArray result = new JsonArray();
		MongoCollection<Document> collection = getDataSource().getDatabase(dbName)
				.getCollection(getLoggerConfig().getAnnounceAddress());

		List<Bson> aggs = new ArrayList<Bson>();

		if (trackingId != null) {
			aggs.add(Aggregates.match(Filters.eq("trackingId", trackingId)));
		}

		if (content != null) {
			aggs.add(Aggregates.match(Filters.regex("message", ".*" + content + ".*")));
		}

		if (source != null) {
			aggs.add(Aggregates.match(Filters.and(Filters.or(Filters.regex("sourceName", ".*" + source + ".*"),
					Filters.eq("sourceHost", source)))));
		}

		if (dates.get(0) != -1) {
			aggs.add(Aggregates.match(Filters.gt("timeStamp", dates.get(0))));
		}

		if (dates.get(1) != -1) {
			aggs.add(Aggregates.match(Filters.lt("timeStamp", dates.get(1))));
		}

		if (levels != null && levels.size() > 0) {
			aggs.add(Aggregates.match(Filters.in("logLevel", levels.stream().map(m -> m.toString()).toList())));
		}

		aggs.add(Aggregates.sort(new Document("timeStamp", -1)));
		aggs.add(Aggregates.limit(size));

		collection.aggregate(aggs).forEach(d -> {
			d.remove("_id");
			synchronized (LogOutputProvider.SIMPLE_DATE_FORMAT) {
				d.replace("date", LogOutputProvider.SIMPLE_DATE_FORMAT.format(d.getDate("date")));
			}
			result.add(new JsonObject(d.toJson()));
		});
		return result;
	}
 
	/**
	 * Returns the active client reference.
	 *
	 * @return client, or {@code null} before connection initialization
	 */
	public MongoClient getDataSource() {
		return dataSource;
	}

	/**
	 * Replaces the client reference used for scheduled operations.
	 *
	 * @param dataSource client to use
	 */
	public void setDataSource(MongoClient dataSource) {
		this.dataSource = dataSource;
	}

}
