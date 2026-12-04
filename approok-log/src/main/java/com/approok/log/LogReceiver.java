package com.approok.log;

import java.util.ArrayList;
import java.util.List;
import java.util.Map.Entry;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.QueueCache;
import com.approok.cache.QueueCacheConfig;
import com.approok.cache.QueueEntry;
import com.approok.cache.SystemCache;
import com.approok.core.Context;
import com.approok.core.async.Handler;
import com.approok.core.eventbus.Consumer;
import com.approok.core.eventbus.EventBus;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.log.audit.AuditLog;
import com.approok.core.type.CacheMode;
import com.approok.core.type.LogLevel;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.SystemLock;
import com.approok.log.store.AcknowledgingLogStoreProvider;
import com.approok.log.store.LogStoreProvider;

/**
 * Registers event bus consumers and queues incoming log records. Construct it during logger
 * application setup. It uses the supplied application context to manage the cache and event
 * bus registrations.
 */
public class LogReceiver {

	private Context context;
	private volatile LogStoreProvider logStoreProvider;

	private String announceAddress;
	private long cachedLogCount;
	private volatile long pushBatchSize;
	private final LongAdder localQueueDrops = new LongAdder();
	private final LogStoreWriter storeWriter;
	private final AtomicBoolean accepting = new AtomicBoolean(true);
	private final EventBus registrationBus;
	private final List<Consumer> registrations = new ArrayList<>();

	/** Cache configuration log. */
	protected QueueCacheConfig< JsonObject> mCacheConfigurationLog;
	/** Cache configuration system lock. */
	protected CacheConfig< Boolean> mCacheConfigurationSystemLock;

	/**
	 * Starts local queue creation and registers consumers for supported log levels.
	 *
	 * @param context the hosting {@link LoggerApplication}, which owns the cache and event bus
	 * @param logStoreProvider persistence destination, or {@code null} for a cache-only receiver
	 * @param announceAddress base event bus address followed by the level suffix on each subscription
	 * @param cachedLogCount log entry capacity, with nonpositive values disabling insertion into the queue
	 * @param pushBatchSize maximum acknowledged batch size or legacy flush threshold
	 */
	public LogReceiver(Context context, LogStoreProvider logStoreProvider, String announceAddress, long cachedLogCount, long pushBatchSize) {
		this.context = context;
		registrationBus = context.eventBus();
		this.setLogStoreProvider(logStoreProvider);
		this.announceAddress = announceAddress;
		this.cachedLogCount = cachedLogCount;
		this.pushBatchSize = pushBatchSize;
		storeWriter = new LogStoreWriter(cachedLogCount, this::getPushBatchSize, this::getLogStoreProvider,
				this::beforeStoreWrite);

		mCacheConfigurationLog = new QueueCacheConfig< JsonObject>(SystemCache.CACHE_LOG + getAnnounceAddress());

		mCacheConfigurationLog.setCacheMode(CacheMode.LOCAL);
		mCacheConfigurationLog.setMaxSize(cachedLogCount);
		mCacheConfigurationLog.setQueueSizeMode(QueueCapacityMode.ACCEPT_NEW);

		mCacheConfigurationSystemLock = new CacheConfig< Boolean>(SystemCache.CACHE_SYSTEM_LOCKS)
				.setCacheMode(CacheMode.LOCAL);

		initLogCache();
		initConsumers();

	}

	private void initLogCache() {

		try {
			getContext().caching().createOrGetQueueCache(mCacheConfigurationLog, hndlr -> {

			});

			getContext().caching().createOrGetCache(mCacheConfigurationSystemLock, hndlr -> {

			});

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	private void initConsumers() {
		for (var level : List.of(LogLevel.INFO, LogLevel.WARNING, LogLevel.ERROR, LogLevel.USER,
				LogLevel.TRACE, LogLevel.DEBUG, LogLevel.AUDIT)) {
			String topic = getAnnounceAddress() + "-" + level.toString().toLowerCase();
			registrations.add(registrationBus.consumer(topic, message -> {
				if (!accepting.get()) return;
				if (level == LogLevel.AUDIT) insertLog(AuditLog.fromJson(message.getBodyAsJsonObject()));
				else insertLog(message.getBodyAsJsonObject());
			}));
		}
	}

	/**
	 * Decodes an AppRook log object and submits it to the receiver. Decoding or synchronous
	 * insertion exceptions are printed to standard error.
	 *
	 * @param log serialized log with the fields expected by {@link Log#fromJson(JsonObject)}
	 */
	public void insertLog(JsonObject log) {
		try {
			insertLog(Log.fromJson(log));
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Submits a decoded log to the optional admission hook and local queue. A successful
	 * return does not acknowledge persistent storage.
	 *
	 * @param log record to admit and queue
	 */
	public void insertLog(Log log) {
		insertLog(log, null);
	}

	void insertLog(Log log, String producerService) {
		if (!accepting.get()) return;

		if (((LoggerApplication) context).getLoggerAppSpi() != null) {
			((LoggerApplication) context).getLoggerAppSpi().logCaught(log, hndlrLogSpi -> {
				if (hndlrLogSpi) {
					doInsertLog(log, producerService);
				}
			});
		} else {
			doInsertLog(log, producerService);
		}

	}

	private void doInsertLog(Log log, String producerService) {
		if (!accepting.get()) return;

		((LoggerApplication) context).exportLog(log, producerService);
		var record = putCache(log);
		if (getLogStoreProvider() instanceof AcknowledgingLogStoreProvider) {
			if (record != null) storeWriter.offer(record);
			return;
		}
		if (getLogStoreProvider() == null || record == null) return;
		QueueCache< JsonObject> cacheLog = getContext().caching().getCache(mCacheConfigurationLog);

		long batchSize = getPushBatchSize();
		if (batchSize <= 0 || cacheLog.store().values().stream()
				.filter(entry -> !entry.getValue().getBoolean("putStore", false))
				.limit(batchSize).count() == batchSize) {

			if (((LoggerApplication) context).getLoggerAppSpi() != null) {
				((LoggerApplication) context).getLoggerAppSpi().beforePushLogs(cacheLog, hndlrLogSpi -> {
					if (hndlrLogSpi) {
						doPushLogs(cacheLog);
					}
				});
			} else {
				doPushLogs(cacheLog);
			}

		}
	}

	/**
	 * Claims the log batch flag, marks pending entries, and passes the batch to the store if present.
	 * Built-in stores release the flag when their scheduled write completes.
	 *
	 * @param cacheLog queue containing entries pending persistence
	 */
	private void doPushLogs(QueueCache< JsonObject> cacheLog) {
		Cache< Boolean> cacheLocks = getContext().caching().getCache(mCacheConfigurationSystemLock);

		boolean locked = cacheLocks.get(SystemLock.LOG_BATCH_OPS) == null ? false
				: cacheLocks.get(SystemLock.LOG_BATCH_OPS);

		if (!locked) {

			cacheLocks.put(SystemLock.LOG_BATCH_OPS, true);

			JsonArray batchLog = new JsonArray();
			List<Entry<Object, QueueEntry<JsonObject>>> cursor = cacheLog.localQuery((k, v) -> v.getValue().getBoolean("putStore", false) == false);

			for (Entry<Object, QueueEntry<JsonObject>> entry : cursor) {
				batchLog.add(entry.getValue().getValue());
				entry.getValue().getValue().put("putStore", true);
			}
			if (getLogStoreProvider() != null) {
				getLogStoreProvider().insertLogs(batchLog);
			}

		}
	}

	private void beforeStoreWrite(Handler<Boolean> decision) {
		var spi = ((LoggerApplication) context).getLoggerAppSpi();
		if (spi == null) {
			decision.handle(true);
		} else {
			getContext().runOnContext(ignored -> {
				try {
					spi.beforePushLogs(getContext().caching().getCache(mCacheConfigurationLog), decision);
				} catch (RuntimeException failure) {
					decision.handle(false);
				}
			});
		}
	}

	private JsonObject putCache(Log log) {
		if (getCachedLogCount() <= 0) {
			return null;
		}

		try {
			JsonObject record = log.toJson();
			QueueCache<JsonObject> cache = getContext().caching().getCache(mCacheConfigurationLog);
			// HTTP requests and EventBus deliveries can insert into the same local cache.
			synchronized (cache) {
				long entryKey = System.currentTimeMillis() + System.nanoTime();
				while (cache.store().containsKey(entryKey)) {
					entryKey++;
				}
				localQueueDrops.add(cache.putValEvictingOldestLocal(entryKey, record));
			}
			return record;
		} catch (Exception e) {
			e.printStackTrace();
			return null;
		}
	}

	void stopPersistence(Runnable stopped) {
		if (accepting.compareAndSet(true, false)) {
			for (var registration : registrations) {
				try {
					registrationBus.removeConsumerRegistration(registration);
				} catch (RuntimeException failure) {
					failure.printStackTrace();
				}
			}
			registrations.clear();
		}
		storeWriter.stop(stopped);
	}

	LoggerApplication.LogPersistenceStats persistenceStats() {
		return storeWriter.stats();
	}

	long localQueueDroppedCount() {
		return localQueueDrops.sum();
	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

	/** {@return the base event bus announce address} */
	public String getAnnounceAddress() {
		return announceAddress;
	}

	/**
	 * Updates the stored base address. Existing subscriptions and cache configuration were created
	 * by the constructor and are not moved by this setter.
	 *
	 * @param announceAddress replacement base address
	 */
	public void setAnnounceAddress(String announceAddress) {
		this.announceAddress = announceAddress;
	}

	/** {@return the number of entries the local log queue can hold} */
	public long getCachedLogCount() {
		return cachedLogCount;
	}

	/**
	 * Updates the threshold that enables local insertion. The existing queue retains its original
	 * capacity.
	 *
	 * @param cachedLogCount entry count used by the insertion check
	 */
	public void setCachedLogCount(long cachedLogCount) {
		this.cachedLogCount = cachedLogCount;
	}

	/** {@return the acknowledged batch limit or legacy flush threshold} */
	public long getPushBatchSize() {
		return pushBatchSize;
	}

	/**
	 * Sets the acknowledged batch limit or the legacy flush threshold.
	 *
	 * @param pushBatchSize record count, or a nonpositive value to submit all pending records
	 */
	public void setPushBatchSize(long pushBatchSize) {
		this.pushBatchSize = pushBatchSize;
	}

	/** {@return the log store provider} */
	public LogStoreProvider getLogStoreProvider() {
		return logStoreProvider;
	}

	/**
	 * Assigns the destination of subsequent batch submissions.
	 *
	 * @param logStoreProvider initialized store, or {@code null} to skip submission
	 */
	public void setLogStoreProvider(LogStoreProvider logStoreProvider) {
		this.logStoreProvider = logStoreProvider;
	}

}
