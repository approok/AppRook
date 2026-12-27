package com.approok.management;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.expr.Q;
import com.approok.cache.query.model.SortDir;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.eventbus.Consumer;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.telemetry.AppRookTelemetryBatch;
import com.approok.core.telemetry.AppRookTelemetryJson;
import com.approok.core.telemetry.AppRookTelemetryTopics;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.type.CacheMode;

/**
 * Consumes telemetry batches from the event bus and submits sampled messages to
 * the management cache. Initialization prepares the cache before adding the consumer.
 */
public class WiTelemetryCollectorService {

	/** Cache telemetry messages. */
	public static final String CACHE_TELEMETRY_MESSAGES = "system.telemetry.messages";
	private static final int MAX_QUEUED_TASKS = 64;

	private final WiApplication app;
	private final TelemetryRetention retention;
	// Own a single bounded lane so ingestion and retention cannot overtake each other.
	private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
			new ArrayBlockingQueue<>(MAX_QUEUED_TASKS),
			Thread.ofPlatform().daemon().name("approok-telemetry-collector").factory());
	private final AtomicBoolean sweepPending = new AtomicBoolean();
	// Measurements follow decoded record instances. Cache replacements and copies are measured separately.
	private final Map<WiTelemetryMessage, Integer> encodedSizes = new WeakHashMap<>();
	private volatile Cache<WiTelemetryMessage> cache;
	private Consumer registration;
	private long retentionTimerId = -1;
	private volatile boolean stopped;
	private volatile String state = "starting";
	private final AtomicLong lastStoredAt = new AtomicLong();
	private final AtomicLong storedRecords = new AtomicLong();
	private final AtomicLong badBatches = new AtomicLong();
	private final AtomicLong expiredRecords = new AtomicLong();
	private final AtomicLong oversizedRecords = new AtomicLong();
	private final AtomicLong writeFailures = new AtomicLong();
	private final AtomicLong retentionFailures = new AtomicLong();
	private final AtomicLong expiredEvictions = new AtomicLong();
	private final AtomicLong capacityEvictions = new AtomicLong();

	/**
	 * Associates the collector with its hosting application.
	 * @param app non-null owner of caching and messaging
	 */
	public WiTelemetryCollectorService(WiApplication app) {
		this(app, new ManagementConfig());
	}

	WiTelemetryCollectorService(WiApplication app, ManagementConfig config) {
		this.app = Objects.requireNonNull(app, "app");
		this.retention = TelemetryRetention.resolve(app.getAppRookConfig(), Objects.requireNonNull(config, "config"));
	}

	/**
	 * Creates or obtains the telemetry cache and registers the ingest consumer.
	 * @param handler receives initialization outcome
	 */
	public void init(Handler<AsyncResult<Void>> handler) {
		initCache().onComplete(result -> {
			AsyncResult<Void> outcome = result;
			if (result.succeeded()) {
				try {
					startCollecting();
				} catch (RuntimeException failure) {
					outcome = Future.failedFuture(failure);
				}
			}
			if (outcome.failed()) {
				synchronized (this) {
					if (!stopped) state = "unavailable";
				}
			}
			handler.handle(outcome);
		});
	}

	private synchronized void startCollecting() {
		if (stopped) throw new IllegalStateException("Telemetry collector stopped");
		if (registration != null) return;
		long interval = Math.clamp(retention.retentionMs() / 4, 250L, 10_000L);
		retentionTimerId = app.periodic(ignored -> scheduleSweep(), interval, interval);
		try {
			var runtime = app.getAppRookConfig();
			String address = runtime == null ? AppRookTelemetryTopics.TELEMETRY_INGEST
					: runtime.resolveTelemetryProducer().getCollectorAddress();
			registration = app.eventBus().consumer(address, this::onBatch);
			state = "ready";
		} catch (RuntimeException failure) {
			app.cancel(retentionTimerId);
			retentionTimerId = -1;
			throw failure;
		}
	}

	synchronized void stop() {
		if (stopped) return;
		stopped = true;
		state = "stopped";
		try {
			app.cancel(retentionTimerId);
		} finally {
			if (registration != null) app.eventBus().getLocalConsumers().remove(registration);
			// In-flight work can complete. Queued requests get a stopped reply from the lane.
			worker.shutdown();
		}
	}

	private Future<Void> initCache() {
		Promise<Void> completion = Promise.promise();
		try {
			CacheConfig<WiTelemetryMessage> cfg = new CacheConfig<>(CACHE_TELEMETRY_MESSAGES);
			if (app.cluster() == null) {
				cfg.setCacheMode(CacheMode.LOCAL);
			} else {
				cfg.setStoreGroup(CacheGroup.nodeName("wilabs-management"));
				cfg.setCacheGroup(CacheGroup.attribute("clusterName", app.getClusterName()));
			}

			app.caching().createOrGetCache(cfg, created -> {
				cache = created;
				completion.tryComplete();
			});
		} catch (RuntimeException failure) {
			completion.tryFail(failure);
		}
		return completion.future();
	}

	private void onBatch(EventBusMessage msg) {
		// EventBus can add a peer socket to the same one-way envelope after dispatch returns.
		boolean expectsReply = msg.isLocal() || msg.getSocket() != null;
		try {
			worker.execute(() -> collectBatch(msg, expectsReply));
		} catch (RejectedExecutionException rejected) {
			rejectBatch(msg, expectsReply, stopped ? "Telemetry collector stopped" : "Telemetry collector is busy");
		}
	}

	private void collectBatch(EventBusMessage msg, boolean expectsReply) {
		if (stopped) {
			rejectBatch(msg, expectsReply, "Telemetry collector stopped");
			return;
		}
		AppRookTelemetryBatch batch;
		try {
			batch = decodeBatch(msg);
		} catch (RuntimeException invalid) {
			badBatches.incrementAndGet();
			reply(msg, expectsReply, "Invalid telemetry batch");
			return;
		}
		if (batch != null && batch.getMessages() != null) {
			try {
				storeBatch(batch.getMessages());
			} catch (RuntimeException failure) {
				rejectBatch(msg, expectsReply, "Telemetry batch could not be collected");
				return;
			}
		}
		reply(msg, expectsReply, null);
	}

	private AppRookTelemetryBatch decodeBatch(EventBusMessage msg) {
		var body = msg.getPayload();
		if (body == null) throw new IllegalArgumentException("Telemetry batch has no body");
		try {
			return AppRookTelemetryJson.decodeBatch(body);
		} finally {
			body.release();
		}
	}

	private void storeBatch(List<WiTelemetryMessage> records) {
		// Keep local writes and removals together under the cache monitor.
		synchronized (cache) {
			try {
				long cutoff = retention.cutoff();
				for (WiTelemetryMessage record : records) {
					if (record == null) continue;
					if (record.getTimestamp() < cutoff) expiredRecords.incrementAndGet();
					else if (retention.hasByteLimit() && sizeOf(record) > retention.maxBytes()) oversizedRecords.incrementAndGet();
					else {
						String nodeId = record.getSourceNodeId() == null ? "-" : record.getSourceNodeId();
						cache.put(nodeId + ":" + record.getSeq(), record).onComplete(written -> {
							if (written.succeeded()) {
								storedRecords.incrementAndGet();
								lastStoredAt.accumulateAndGet(System.currentTimeMillis(), Math::max);
							} else writeFailures.incrementAndGet();
						});
					}
				}
			} finally {
				enforceCapacity();
			}
		}
	}

	private void rejectBatch(EventBusMessage msg, boolean expectsReply, String failure) {
		writeFailures.incrementAndGet();
		reply(msg, expectsReply, failure);
	}

	private void reply(EventBusMessage msg, boolean expectsReply, String failure) {
		if (!expectsReply || msg.isTerminated()) return;
		try {
			if (failure == null) msg.replySuccess();
			else msg.replyFail(failure);
		} catch (Exception replyFailure) {
			app.logger().warn("Telemetry batch reply could not be delivered");
		}
	}

	private void scheduleSweep() {
		if (stopped || !sweepPending.compareAndSet(false, true)) return;
		try {
			worker.execute(this::sweepRetention);
		} catch (RejectedExecutionException rejected) {
			sweepPending.set(false);
			if (!stopped) logRetentionFailure(rejected);
		}
	}

	private void sweepRetention() {
		var removals = new ArrayList<Future<?>>();
		try {
			if (stopped) return;
			synchronized (cache) {
				if (canPrune() && cache.getSize() > 0) {
					removals.add(removeRecords(Q.val("timestamp").lt(retention.cutoff()).end(), expiredEvictions));
					removals.addAll(enforceCapacity());
				}
			}
		} catch (RuntimeException failure) {
			logRetentionFailure(failure);
		} finally {
			Futures.join(removals.toArray(Future<?>[]::new)).onComplete(outcome -> sweepPending.set(false));
		}
	}

	private List<Future<?>> enforceCapacity() {
		if (!canPrune()) return List.of();
		if (!retention.hasByteLimit()) {
			long excess = cache.getSize() - retention.maxRecords();
			if (excess <= 0) return List.of();
			return List.of(removeRecords(CacheQuery.all()
					.orderBy(Q.orderBy("timestamp", SortDir.ASC), Q.orderByKey(null, SortDir.DESC))
					.limit(Math.toIntExact(excess)), capacityEvictions));
		}

		long bytes = 0;
		var rejected = new ArrayList<Object>();
		for (var entry : cache.store().entrySet()) {
			int weight = sizeOf(entry.getValue());
			if (weight > retention.maxBytes()) {
				// A record admitted under an older limit must not evict other records after restart.
				rejected.add(entry.getKey());
			} else {
				bytes += weight;
			}
		}
		int count = cache.store().size() - rejected.size();
		if (count > retention.maxRecords() || bytes > retention.maxBytes()) {
			var oldestFirst = cache.store().entrySet().stream()
					.filter(entry -> sizeOf(entry.getValue()) <= retention.maxBytes())
					.sorted(Comparator.<Map.Entry<Object, WiTelemetryMessage>>comparingLong(row -> row.getValue().getTimestamp())
							.thenComparing(row -> String.valueOf(row.getKey()), Comparator.reverseOrder()))
					.toList();
			for (var entry : oldestFirst) {
				if (count <= retention.maxRecords() && bytes <= retention.maxBytes()) break;
				rejected.add(entry.getKey());
				bytes -= sizeOf(entry.getValue());
				count--;
			}
		}
		return removeKeys(rejected);
	}

	private int sizeOf(WiTelemetryMessage record) {
		return encodedSizes.computeIfAbsent(record, AppRookTelemetryJson::recordSizeBytes);
	}

	private List<Future<?>> removeKeys(List<Object> keys) {
		if (keys.isEmpty()) return List.of();
		// Bound each removal request when a startup limit is much lower than the recovered size.
		var removals = new ArrayList<Future<?>>();
		int pageSize = 128;
		for (int start = 0; start < keys.size(); start += pageSize) {
			var page = keys.subList(start, Math.min(start + pageSize, keys.size()));
			removals.add(removeRecords(Q.key().in(page.toArray()).end(), capacityEvictions));
		}
		return removals;
	}

	private boolean canPrune() {
		return cache.getCluster() == null || cache.getConfig().getCacheMode() == CacheMode.LOCAL || cache.isPrimaryReady();
	}

	private Future<List<Object>> removeRecords(CacheQuery query, AtomicLong evictions) {
		return cache.remove(query).onSuccess(keys -> { if (keys != null) evictions.addAndGet(keys.size()); })
				.onFailure(this::logRetentionFailure);
	}

	private void logRetentionFailure(Throwable failure) {
		retentionFailures.incrementAndGet();
		app.logger().warn("Telemetry retention cleanup failed");
	}

	Health health() {
		var current = cache;
		long last = lastStoredAt.get();
		return new Health(state, last == 0 ? null : last, current == null ? null : current.getSize(), storedRecords.get(),
				badBatches.get(), expiredRecords.get(), oversizedRecords.get(), writeFailures.get(), retentionFailures.get(),
				expiredEvictions.get(), capacityEvictions.get());
	}

	/**
	 * Reports retained telemetry counts and collector errors.
	 */
	record Health(String state, Long lastStoredAt, Long cachedRecords, long storedRecords, long invalidBatches,
			long expiredOnArrival, long oversizedOnArrival, long writeFailures, long retentionFailures, long ageEvictions, long capacityEvictions) {}

	/** {@return the telemetry cache, or null before it is initialized} */
	public Cache<WiTelemetryMessage> getCache() {
		return cache;
	}
}
