package com.approok.log;

import com.approok.cache.QueueCache;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.log.store.LogStoreProvider;
import com.approok.provider.core.DataSourceProvider;

/**
 * Customizes logger setup, log admission, external export, and batch flushing. Register an
 * implementation before deployment. Complete decision callbacks with a non-null boolean so the
 * receiver can proceed.
 * @author muharrem ugurelli
 */
public interface LoggerApplicationSpi {

	/**
	 * Observes startup of the configured built-in store.
	 *
	 * @param dataSourceProvider initialized underlying provider
	 */
	public void dataProviderInitialized(DataSourceProvider dataSourceProvider);

	/**
	 * Observes a reported built-in store startup failure.
	 *
	 * @param cause startup failure
	 */
	public void dataProviderInitializingException(Throwable cause);

	/**
	 * Decides whether to accept an incoming log.
	 *
	 * @param log incoming record
	 * @param handler invoke with {@code true} to admit the log or {@code false} to drop it
	 */
	public void logCaught(Log log, Handler<Boolean> handler);

	/**
	 * Prepares a copy of an admitted record for the configured OTLP destination. This runs on the
	 * export worker before the approved message check and may overlap the other SPI hooks. Return
	 * promptly and finish any edits before returning. A runtime exception drops this external copy.
	 *
	 * @param record detached copy with an editable outbound message
	 * @return true to export the copy or false to drop it
	 */
	default boolean beforeExport(LogExportRecord record) {
		return true;
	}

	/**
	 * Decides whether to submit a pending batch to the store.
	 *
	 * @param cacheLog live queue of recent records. An acknowledging store can still write
	 *                 pending records that were evicted from this queue
	 * @param handler invoke with {@code true} to attempt persistence or {@code false} to skip this attempt
	 */
	public void beforePushLogs(QueueCache< JsonObject> cacheLog, Handler<Boolean> handler);
	
	/**
	 * Supplies an optional custom store when no built-in connection options are configured.
	 *
	 * @param handler invoke with the initialized store or a failure. A successful null result selects cache-only ingestion
	 */
	public void initLogStoreProvider(Handler<AsyncResult<LogStoreProvider>> handler);

}
