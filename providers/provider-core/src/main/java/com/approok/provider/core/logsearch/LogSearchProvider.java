package com.approok.provider.core.logsearch;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.provider.core.DataSourceProvider;

/**
 * Indexes and searches AppRook log records. Implement this interface for another search backend,
 * and keep page order and continuation cursors consistent so a caller can resume a search.
 */
public interface LogSearchProvider extends DataSourceProvider {
    /**
     * Provisions the configured index with the log schema. Call this once before writing.
     *
     * @param handler the callback to invoke for this operation
     */
    void createIndex(Handler<AsyncResult<Void>> handler);

    /**
     * Indexes a log under a unique ID and waits for search visibility.
     * The source record must stay unchanged until the callback.
     *
     * @param id the identifier of the resource
     * @param log the log record to store or return
     * @param handler the callback to invoke for this operation
     */
    void index(String id, JsonObject log, Handler<AsyncResult<Void>> handler);

    /**
     * Searches the live index in timestamp-descending, ID-ascending order.
     *
     * @param query the log search criteria
     * @param handler the callback to invoke for this operation
     */
    void search(LogSearchQuery query, Handler<AsyncResult<LogSearchPage>> handler);

    /**
     * Stops intake, drains accepted requests and closes the transport.
     *
     * @param handler the callback to invoke for this operation
     */
    void close(Handler<AsyncResult<Void>> handler);
}
