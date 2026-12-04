package com.approok.cache;

import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.type.CacheEventType;

import java.util.List;
import java.util.Map.Entry;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;

/**
 * Named key-value cache. Use {@link #get(Object)} for a local read, {@link #query} for
 * routed row retrieval, and {@link #aggregate} to count on one store. Check asynchronous
 * results before treating operations as successful.
 * @param <V> cache value type
 */
public interface WiCache<V> {

	/** {@return the name under which the cache is registered} */
	public String getName();

	/** {@return the node ID currently recorded as primary} */
	public String getPrimaryNodeId();

	/**
	 * Reads this node's copy. A node that routes requests can have no local copy of a key.
	 * @param key non-null cache key
	 * @return the local value, or null if absent
	 */
	public default V get(Object key) {
		return store().get(key);
	}

	/** {@return the mutable backing store, whose direct mutations bypass cache operation hooks} */
	public ConcurrentHashMap<Object, V> store();

	/**
	 * Collects entries through the cache's query path.
	 *
	 * @param handler callback that receives the entries or a reported failure
	 */
	public void getAll(Handler<AsyncResult<List<Entry<Object, V>>>> handler);

	/**
	 * Retrieves rows according to the descriptor. The built-in cache can route the query
	 * to a store.
	 * @param queryExpr descriptor for filtering, ordering, paging or row selection
	 * @param handler callback receiving rows or failure
	 */
	public void query(CacheQuery queryExpr, Handler<AsyncResult<EvalResult<V>>> handler);

    /**
     * Counts entries on one store. The built-in wrapper defaults to the primary for clustered
     * caches and the local store for local caches. The default interface method reports
     * unsupported operation through the callback.
     * @param query descriptor with a scalar count operation
     * @param options target and requested budgets
     * @param handler callback receiving the count or a cause
     */
    default void aggregate(CacheQuery query, com.approok.cache.query.aggregate.AggregateOptions options,
            Handler<AsyncResult<com.approok.cache.query.aggregate.ScalarAggregateResult>> handler) {
        handler.handle(Future.failedFuture(new UnsupportedOperationException("Scalar aggregates are unsupported by this cache")));
    }

	/**
	 * Filters the entries stored on the current node.
	 *
	 * @param predicate test that receives each entry key and value
	 * @return matching local entries
	 */
	public List<Entry<Object, V>> localQuery(BiPredicate<Object, V> predicate);

	/**
	 * Returns the accumulated entries from this node's local store.
	 *
	 * @return local cache contents as an evaluation result
	 */
	public EvalResult<V> getAllLocale();

	/**
	 * Records the primary identifier on the local instance.
	 *
	 * @param primaryNodeId new local primary node ID
	 */
	public void setLocalPrimaryNodeId(String primaryNodeId);

	/**
	 * Updates the primary node identifier for the cache.
	 *
	 * @param primaryNodeId new identifier of the primary node
	 */
	public void setPrimaryNodeId(String primaryNodeId);

	/**
	 * Writes an entry to the local store.
	 *
	 * @param key cache entry key
	 * @param value cache entry value
	 * @return previous value associated with the key
	 */
	public V putLocal(Object key, Object value);

	/**
	 * Writes a mapping and returns the operation's eventual result. Local writes return
	 * the previous value. Distributed writes return the supplied value on success.
	 * An offline replica can be queued for delivery. An online replica must acknowledge.
	 * @param key cache key
	 * @param value value to store
	 * @return write outcome
	 */
	public Future<V> put(Object key, V value);

	/**
	 * Removes matching entries according to a row-selection descriptor.
	 * @param removeQuery selection used for removal
	 * @return operation outcome containing removed keys on success
	 */
	public Future<List<Object>> remove(CacheQuery removeQuery);

	/**
	 * Sends a cache update to the specified remote node.
	 *
	 * @param node cluster node targeted by this operation
	 * @param message message to process
	 * @param handler callback for the operation result
	 * @return cache wrapper handling the operation
	 */
	public CacheWrapper<V> putToRemote(ClusterNode node, CacheMessage<?> message,
			Handler<AbstractInteractMessage> handler);

	/**
	 * Transfers the local cache contents to the specified remote node.
	 *
	 * @param node cluster node targeted by this operation
	 * @param handler callback that receives the completion outcome
	 */
	public void putAllToRemote(ClusterNode node, Handler<AsyncResult<Void>> handler);

	/**
	 * Applies an entry sent by another cache node.
	 *
	 * @param key cache entry key
	 * @param value cache entry value
	 * @param handler callback that receives the completion outcome
	 */
	public void putFromRemote(Object key, Object value, Handler<AsyncResult<Void>> handler);

	/**
	 * Returns the configured group used to select nodes for this cache.
	 *
	 * @return cache group, or {@code null} when no group is set
	 */
	default CacheGroup getCacheGroup() {
		if (getConfig() != null) {
			return getConfig().getCacheGroup();
		}
		return null;
	}

	/** {@return the cache descriptor as JSON} */
	public JsonObject toJsonObject();

	/**
	 * Applies a peer's removal request to matching local entries.
	 *
	 * @param removeQuery remove query for this operation
	 * @param handler callback that receives the result or a reported failure
	 */
	public void removeFromRemote(CacheQuery removeQuery, Handler<AsyncResult<List<Object>>> handler);

	/**
	 * Returns the settings used by this cache instance.
	 *
	 * @return configuration for this cache
	 */
	public WiCacheConfig<V> getConfig();

	/**
	 * Propagates the new primary identifier to the supplied peers.
	 *
	 * @param primaryNodeId identifier of the primary node for this operation
	 * @param remoteNodes peers to notify of the primary change
	 */
	public void updatePrimaryNodeId(String primaryNodeId, List<ClusterNode> remoteNodes);

	/**
	 * Returns the current size reported by the cache implementation.
	 *
	 * @return entry count
	 */
	public long getSize();

	/** Disposes the cache and clears its local entries. */
	public void dispose();

	/** Clears entries through the cache's configured operation path. */
	public void clear();

	/** Clears entries on the current node. */
	public void clearLocal();

	/**
	 * Snapshot of waiting, in-flight and blocked replication records. Only validated ACKs remove delivered records.
	 *
	 * @return current snapshot of outstanding replication records by sequence
	 */
	public ConcurrentHashMap<Long, CacheRemoteQueueEntry> getRemoteQueue();

	/**
	 * Dispatches an entry event to registered listeners.
	 *
	 * @param eventType kind of entry change
	 * @param key affected entry key
	 * @param oldVal value before the change
	 * @param newVal value after the change
	 */
	public void invokeListeners(CacheEventType eventType, Object key, V oldVal, V newVal);

}
