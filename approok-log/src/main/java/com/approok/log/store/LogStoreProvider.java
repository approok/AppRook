package com.approok.log.store;

import java.util.List;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.provider.core.DataSourceProvider;

/**
 * Stores batches for the AppRook logger and reads them back for inspection. Implement this
 * interface to add a storage backend. Initialize the connection before use and release the
 * receiver's batch flag after each attempt when integrated with the logger receiver.
 */
public interface LogStoreProvider {
	
	/**
	 * Returns the settings the store uses to locate its records.
	 *
	 * @return the store configuration
	 */
	public LoggerConfig getLoggerConfig();
	
	/**
	 * Starts the storage connection and exposes the initialized data source provider to the caller.
	 *
	 * @param handler receives the data source provider or a reported initialization failure
	 */
	public void initConnection(Handler<AsyncResult<DataSourceProvider>> handler);
	
	/**
	 * Queries persisted records in descending timestamp order. Matching semantics depend on the backend.
	 *
	 * @param levels allowed levels, or {@code null} to omit the filter
	 * @param trackingId tracking identifier, or {@code null} to omit the filter
	 * @param source source host or name filter, or {@code null} to omit it
	 * @param content message filter, or {@code null} to omit it
	 * @param dates lower and upper epoch millisecond bounds, in that order. Use {@code -1} for an open bound
	 * @param size maximum number of rows requested
	 * @param handler receives the records or a failure reported by the store
	 */
	public void fetchLogs(List<LogLevel> levels, String trackingId, String source, String content, List<Long> dates, int size, Handler<AsyncResult<JsonArray>> handler);

	/**
	 * Schedules persistence of pending log objects. The caller receives no per-batch completion
	 * callback. A receiver-integrated store must release the log batch flag after an attempt.
	 *
	 * @param logs batch of JSON log objects to submit
	 */
	public void insertLogs(JsonArray logs);
}
