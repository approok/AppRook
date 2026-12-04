package com.approok.log;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import com.approok.cache.QueueCache;
import com.approok.cache.SystemCache;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.LogStoreProvider;

/**
 * Queries the receiver's local log queue and optionally fills the result from a persistent
 * store. Construct it with the same announce address as the receiver and use it after the
 * receiver has created its queue.
 */
public class LogCollector {

	private final Context context;
	private final LogStoreProvider logStoreProvider;
	private LoggerConfig loggerConfig;

	/**
	 * Creates a reader for an existing receiver queue.
	 *
	 * @param context context hosting the log queue
	 * @param logStoreProvider persistent reader, or {@code null} for cached queries only
	 * @param loggerConfig settings identifying the queue and the availability of persistence
	 */
	public LogCollector(Context context, LogStoreProvider logStoreProvider, LoggerConfig loggerConfig) {
		this.context = context;
		this.logStoreProvider = logStoreProvider;
		this.setLoggerConfig(loggerConfig);

	}

	private List<JsonObject> fetchLogFromCache(List<LogLevel> levels, String trackingId, String source, String content, List<Long> dates) {

		QueueCache< JsonObject> logcache = getContext().caching()
				.getWiCache(SystemCache.CACHE_LOG + getLoggerConfig().getAnnounceAddress());

		long start = dates.get(0);
		long end = dates.get(1);

		boolean noTime = dates == null || (start==-1 && end==-1) ;

		return logcache.valQuery((k, v) -> {
			Long ts = null;
			try {
				ts = v.getLong("timeStamp");
			} catch (Exception ignore) {
			}
			// If time filtering is requested but entry has no timestamp, ignore the entry.
			boolean timeOk = noTime || (ts != null && ((ts >= start || start == -1) && (ts <= end || end == -1)));

			return (content == null || v.getString("message").contains(content))
					&& (source == null || v.getString("sourceName", "").contains(source)
							|| v.getString("sourceHost", "").contains(source))
					&& (trackingId == null || v.getString("trackingId", "").equals(trackingId))
					&& (levels == null || levels.contains(LogLevel.of(v.getString("logLevel"))))
					&& timeOk;
		});

	}

	/**
	 * Returns log entries in descending timestamp order. The collector takes matches from the
	 * cache first and asks the persistent store to fill any remaining slots. Persistent filters
	 * follow the backing implementation, and the {@code system} flag is applied to cache entries only.
	 * The cache-only result is delivered inline. A malformed argument or cache entry can throw
	 * before the callback runs.
	 *
	 * @param logLevels levels to include, or {@code null} for all levels
	 * @param trackingId exact tracking identifier, or {@code null} to omit the filter
	 * @param source source name or host filter, or {@code null} to omit it
	 * @param content message content filter, or {@code null} to omit it
	 * @param dates two non-null bounds in epoch milliseconds, start then end. Use {@code -1} for an open bound
	 * @param cached whether to skip persistent fallback
	 * @param system the system flag required for cached entries
	 * @param size positive maximum number of rows to collect
	 * @param handler receives the JSON array or a reported store failure
	 */
	public void fetchLogs(List<LogLevel> logLevels, String trackingId, String source, String content, List<Long> dates, boolean cached, boolean system, int size,
			Handler<AsyncResult<JsonArray>> handler) {

		JsonArray result = new JsonArray();
		List<JsonObject> cachedLogs = fetchLogFromCache(logLevels, trackingId, source, content, dates);

		for (JsonObject entry : cachedLogs) {
			if (entry.getBoolean("system") != system) { 
				continue;
			}
			result.add(entry);
			if (result.size() >= size) {
				break;
			}
		}

		if (cached || !isDataProviderInitialized() || result.size() >= size) {
			List<JsonObject> logs= result.getList();
			Collections.sort(logs, Collections.reverseOrder(Comparator.comparingLong(a->a.getLong("timeStamp", 0L))));
			
			handler.handle(Future.succeededFuture(new JsonArray(logs)));
		} else {

			getLogStoreProvider().fetchLogs(logLevels, trackingId, source, content, dates, size - result.size(), handlerFetch -> {
				if (handlerFetch.succeeded()) {
					try {
						for (Object entry : handlerFetch.result()) {
							result.add(entry);
							if (result.size() >= size) {
								break;
							}
						}
						List<JsonObject> logs= result.getList();
						Collections.sort(logs, Collections.reverseOrder(Comparator.comparingLong(a->a.getLong("timeStamp", 0L))));
						handler.handle(Future.succeededFuture(new JsonArray(logs)));
						System.gc();
					}catch (Exception e) {
						handler.handle(Future.failedFuture(e));
					}
				
				} else {
					handler.handle(Future.failedFuture(handlerFetch.cause().getMessage()));
				}
			});

		}

	}

	private boolean isDataProviderInitialized() {
		return getLoggerConfig().getDataProviderConnectionOptions() != null;
	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/** {@return the log store provider} */
	public LogStoreProvider getLogStoreProvider() {
		return logStoreProvider;
	}

	/** {@return the logger configuration} */
	public LoggerConfig getLoggerConfig() {
		return loggerConfig;
	}

	/**
	 * Replaces the configuration used by subsequent queries. The new announce address must refer
	 * to an existing receiver queue.
	 *
	 * @param loggerConfig configuration for future queries
	 */
	public void setLoggerConfig(LoggerConfig loggerConfig) {
		this.loggerConfig = loggerConfig;
	}

}
