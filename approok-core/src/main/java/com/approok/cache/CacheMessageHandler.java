package com.approok.cache;

import java.util.List;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.message.AbstractInteractMessage; 
 
/** Operations dispatched when a cache message arrives from the cluster. */
public interface CacheMessageHandler { 

	
	/**
	 * Handles a peer's request for cache synchronization.
	 *
	 * @param message message to process
	 * @param handler callback that receives the cache sync holder result or a reported failure
	 */
	public void syncRequest(AbstractInteractMessage message, Handler<AsyncResult<CacheSyncHolder>> handler);
	
	/**
	 * Consumes a peer's response to a cache synchronization request.
	 *
	 * @param message message to process
	 * @param handler callback that receives the completion outcome
	 */
	public void syncResponse(CacheSyncHolder message, Handler<AsyncResult<Void>> handler);
	
	/**
	 * Registers the cache described by a peer's creation message.
	 *
	 * @param message message to process
	 * @param handler callback that receives the completion outcome
	 */
	public void create(AbstractInteractMessage message, Handler<AsyncResult<Void>> handler);
	
	/**
	 * Executes the selection requested in an incoming cache message.
	 *
	 * @param cacheMessage cache message for this operation
	 * @param handler callback that receives the completion outcome
	 */
	public void query(CacheMessage< ?> cacheMessage, Handler<AsyncResult<Void>> handler);

    /**
     * Handles a remote aggregate request. The default reports that this request is unsupported.
     *
     * @param message message to process
     * @param handler callback that receives the scalar aggregate result result or a reported failure
     */
    default void aggregate(AbstractInteractMessage message,
            Handler<AsyncResult<com.approok.cache.query.aggregate.ScalarAggregateResult>> handler) {
        handler.handle(com.approok.core.async.Future.failedFuture(
                new com.approok.cache.query.aggregate.AggregateException(
                        com.approok.cache.query.aggregate.AggregateException.Code.UNSUPPORTED_VERSION)));
    }
	
	/**
	 * Applies a peer's cache entry update.
	 *
	 * @param cacheMessage cache message for this operation
	 * @param handler callback that receives the completion outcome
	 */
	public void put(CacheMessage<?> cacheMessage, Handler<AsyncResult<Void>> handler);

	/**
	 * Applies a peer's request to remove matching entries.
	 *
	 * @param cacheMessage cache message for this operation
	 * @param handler callback that receives the result or a reported failure
	 */
	public void remove(CacheMessage< ?> cacheMessage, Handler<AsyncResult<List<Object>>> handler);
	
	/**
	 * Disposes the local cache identified by a peer's lifecycle request.
	 *
	 * @param cacheName registered cache name
	 * @param handler callback that receives the completion outcome
	 */
	public void dispose(String cacheName,Handler<AsyncResult<Void>> handler);

	/**
	 * Updates the named cache's primary node from a peer's notification.
	 *
	 * @param cacheName registered cache name
	 * @param PrimaryNodeId identifier of the reported primary node
	 * @param handler callback that receives the completion outcome
	 */
	public void setPrimaryNodeId(String cacheName, String PrimaryNodeId, Handler<AsyncResult<Void>> handler);
    /**
     * Extracts the cache name and primary node from the message and forwards the update.
     *
     * @param message message to process
     * @param handler callback that receives the completion outcome
     */
    default void setPrimaryNodeId(CacheMessage<?> message, Handler<AsyncResult<Void>> handler) {
        setPrimaryNodeId(message.getCacheName(), message.getPrimaryNodeId(), handler);
    }
    /**
     * Handles primary ownership handoff. The default reports that durable handoff is unsupported.
     *
     * @param message message to process
     * @param handler callback that receives the object result or a reported failure
     */
    default void handoff(CacheMessage<?> message, Handler<AsyncResult<Object>> handler) {
        handler.handle(com.approok.core.async.Future.failedFuture("Durable cache handoff is unsupported"));
    }
	
	/**
	 * Reports successful completion of a cache protocol operation.
	 *
	 * @param message message to process
	 */
	public void opsSuccess(AbstractInteractMessage message);
	
	/**
	 * Reports a failed cache protocol operation.
	 *
	 * @param message message to process
	 */
	public void opsFail(AbstractInteractMessage message);
}
