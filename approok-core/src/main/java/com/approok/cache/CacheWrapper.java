package com.approok.cache;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import org.apache.commons.lang3.SerializationUtils;

import com.approok.cache.query.eval.CacheQueryEvaluator;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.doc.CompactDocumentFactory;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.type.CacheEventType;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.TcpMessageCode;

/**
 * Common implementation for ordinary and queue caches. Uses the local map on a store
 * node and routes requests from nodes without a store. Clustered writes use the primary;
 * local writes update the local store directly.
 * @param <V> cache value type
 * @author muharrem ugurelli
 */
public abstract class CacheWrapper<V> implements WiCache<V> {
    private volatile CacheActivity activity;

    void observeActivity(CacheActivity activity) { this.activity = activity; }

    /**
     * Counts one logical read call on the node that starts it, when activity collection
     * is enabled. The call may be routed to another node.
     */
    protected final void recordCacheRead() {
        var observed = activity;
        if (observed != null) observed.read();
    }

    /**
     * Counts one logical write call on the node that starts it, when activity collection
     * is enabled. This records the call before its routing and outcome are known.
     */
    protected final void recordCacheWrite() {
        var observed = activity;
        if (observed != null) observed.write();
    }

	/** Creates an unconfigured cache wrapper for initialization by a concrete cache. */
	public CacheWrapper() {
	}

	private ConcurrentHashMap<Object, V> store = new ConcurrentHashMap<Object, V>();
	private String name;
	private volatile String primaryNodeId;
	private Cluster cluster;
	private Context context;
	private ConcurrentHashMap<Long, CacheRemoteQueueEntry> remoteQueue = new ConcurrentHashMap<Long, CacheRemoteQueueEntry>();

	// number of record count in remote nodes to use when re-balance processing
	private final Map<String, AtomicLong> norInNodes = new ConcurrentHashMap<>();
	private CompactDocumentFactory compactFactory = new CompactDocumentFactory();
    CacheDurableStore durableStore;
    volatile boolean replicationDisposed;
    CachePrimaryHandoff primaryHandoff;
    String initialLeadership;
    void installPrimaryNodeId(String value) { primaryNodeId = value; }
    /**
     * Returns the leadership metadata produced by durable primary handoff.
     *
     * @return encoded leadership metadata, or {@code null} when handoff is disabled
     */
    public String leadershipMetadata() { return primaryHandoff == null ? null : primaryHandoff.metadata(); }
    /**
     * Checks whether this node is the primary and its handoff is ready.
     *
     * @return whether writes can proceed on this node as primary
     */
    public boolean isPrimaryReady() {
        return java.util.Objects.equals(getPrimaryNodeId(), getContext().id()) && (primaryHandoff == null || primaryHandoff.state.ready);
    }
    /**
     * Returns the current term recorded by durable primary handoff.
     *
     * @return recorded term, or zero when handoff is disabled
     */
    public long getPrimaryTerm() { return primaryHandoff == null ? 0 : primaryHandoff.state.term; }
    private void requirePrimaryWritable() { if (primaryHandoff != null && isLocalPrimary()) primaryHandoff.requireWritable(); }

    @SuppressWarnings("unchecked")
    synchronized void restoreDurableState() {
        CacheDurableStore.State recovered = durableStore.state();
        SerializationUtils.clone(new HashMap<>(recovered.data)).forEach((key, value) -> storeLocal(key, value));
        replicationReceipts.putAll(recovered.receipts);
        replicationReceiptBytes = recovered.receipts.values().stream()
                .mapToLong(receipt -> receipt.removedKeys() == null ? 0 : receipt.removedKeys().length).sum();
        CacheReplicationConfig config = getConfig().getReplication();
        long pendingBytes = recovered.pending.values().stream().mapToLong(entry -> entry.message().length).sum();
        if (recovered.pending.size() > config.getMaxPendingEntries() || pendingBytes > config.getMaxPendingBytes()
                || replicationReceipts.size() > config.getMaxReceiptStreams() || replicationReceiptBytes > config.getMaxReceiptBytes())
            throw new IllegalStateException("Recovered cache exceeds configured replication limits: " + getName());
    }

    /** Clears local entries and records the clear in the durable store when configured. */
    protected synchronized void clearDurableLocal() {
        if (!replicationDisposed) requirePrimaryWritable();
        if (durableStore != null) durableStore.mutate(new CacheDurableStore.Mutation(null, null, null, true, null, null));
        store().clear();
    }

	/**
	 * Reads entries locally on a store node or requests them from a store remotely.
	 * @param handler non-null result callback, which may run inline for a local read
	 */
	public void getAll(Handler<AsyncResult<List<ConcurrentHashMap.Entry<Object, V>>>> handler) {
        Promise<List<ConcurrentHashMap.Entry<Object, V>>> result = Promise.promise();
        result.onComplete(handler);
        try { getAllInternal(reply -> relay(result, reply)); }
        catch (Exception error) { result.tryFail(error); }
    }

    private void getAllInternal(Handler<AsyncResult<List<ConcurrentHashMap.Entry<Object, V>>>> handler) {
        if (getContext().caching().isStoreNode(this)) {
            recordCacheRead();
            handler.handle(Future.succeededFuture(store.entrySet().stream().collect(Collectors.toList())));
            return;
        }
        // Remote queries return EvalResult, including typed keys and values, not a JSON array.
        query(CacheQuery.all(), reply -> {
            if (reply.failed()) { handler.handle(Future.failedFuture(reply.cause())); return; }
            if (!reply.succeeded()) return;
            List<Map.Entry<Object, V>> entries = new ArrayList<>();
            if (reply.result() != null && reply.result().getEntries() != null)
                reply.result().getEntries().forEach(entry -> entries.add(new CacheEntryImpl<>(entry.getKey(), entry.getValue())));
            handler.handle(Future.succeededFuture(entries));
        });
    }

	/**
	 * Evaluates inline on this node when it stores the cache. Otherwise selects a remote
	 * store and requests the results. The callback receives a failure when no store exists.
	 * @param queryExpr row query descriptor
	 * @param handler non-null callback for rows or failure
	 */
	@Override
	public void query(CacheQuery queryExpr, Handler<AsyncResult<EvalResult<V>>> handler) {
        recordCacheRead();
        Promise<EvalResult<V>> result = Promise.promise();
        result.onComplete(handler);
        try { queryInternal(queryExpr, reply -> relay(result, reply)); }
        catch (Exception error) { result.tryFail(error); }
    }

    @Override
    public void aggregate(CacheQuery query, com.approok.cache.query.aggregate.AggregateOptions options,
            Handler<AsyncResult<com.approok.cache.query.aggregate.ScalarAggregateResult>> handler) {
        recordCacheRead();
        getContext().caching().aggregates().execute(this, query, options, handler);
    }

    private void queryInternal(CacheQuery queryExpr, Handler<AsyncResult<EvalResult<V>>> handler) {
		if (getContext().caching().isStoreNode(this)) {

			CacheQueryEvaluator<V> cacheQueryEvaluator = CacheQueryEvaluator.newInstance();
			EvalResult<V> queryResult = cacheQueryEvaluator.evaluate(store, queryExpr);

			handler.handle(Future.succeededFuture(queryResult));

		} else {
			List<ClusterNode> storeNodes = getContext().caching().getStoreNodes(this, false);
			if (storeNodes.size() > 0) {
				Random random = new Random();
				CacheMessage<V> cacheMessage = CacheMessage.fromQuery(this, queryExpr);
				cacheMessage.setCode(TcpMessageCode.TCP_COM_CACHE_QUERY);
				int randomNodeIndex = random.nextInt(storeNodes.size());

				getCluster().getCommunicationSpi().send(storeNodes.get(randomNodeIndex), cacheMessage, new Handler<AbstractInteractMessage>() {

					@SuppressWarnings("unchecked")
					@Override
					public void handle(AbstractInteractMessage event) {
                        if (event.failed()) { handler.handle(Future.failedFuture(event.cause())); return; }
						if (!event.succeeded()) return;
						try {
							EvalResult<V> evalResult = readResponsePayload(event);
							handler.handle(Future.succeededFuture(evalResult));
						} catch (Exception e) {
							handler.handle(Future.failedFuture(e));
						}

					}
				});

			} else {
				handler.handle(Future.failedFuture(new NoStoreNodeException(name)));
			}

		}

	}

	@Override
	public EvalResult<V> getAllLocale() {
		recordCacheRead();

		CacheQueryEvaluator<V> evaluator = new CacheQueryEvaluator();

		List<ResultEntry<V>> dtoEntries = new ArrayList<>(store().size());
		for (var e : store.entrySet()) {
			Object norm = evaluator.normalizeResultValue(e.getValue());
			@SuppressWarnings("unchecked")
			V casted = (V) norm;
			dtoEntries.add(new ResultEntry<>(e.getKey(), casted));
		}

		return new EvalResult<>(
				dtoEntries,
				store.size(),
				store.size(),
				store.size(),
				false,
				false,
				0,
				0,
				0,
				0);

	}

    /**
     * Writes through the local store or the current primary and captures failures in the
     * returned future.
     * @param key non-null key
     * @param value non-null value
     * @return write outcome with the previous local value or the new distributed value
     */
	@Override
    public synchronized Future<V> put(Object key, V value) {
        recordCacheWrite();
        Promise<V> result = Promise.promise();
        try {
            java.util.Objects.requireNonNull(key); java.util.Objects.requireNonNull(value);
            if (getCluster() == null || getConfig().getCacheMode() == CacheMode.LOCAL) {
                result.tryComplete(putLocal(key, value));
            } else if (isLocalPrimary()) {
                requirePrimaryWritable();
                putToRemotes(key, value, true, reply -> {
                    if (reply.failed()) result.tryFail(reply.cause());
                    else if (reply.succeeded()) result.tryComplete(value);
                });
            } else {
                putToPrimary(key, value, reply -> {
                    if (reply.failed()) result.tryFail(reply.cause());
                    else if (reply.succeeded()) result.tryComplete(value);
                });
            }
        } catch (Exception error) { result.tryFail(error); }
        return result;
    }

	private void putToPrimary(Object key, V value, Handler<AbstractInteractMessage> handler) {

		CacheMessage<V> cacheMessage = CacheMessage.from(this, key, value);
		putToRemote(getCluster().getNodeById(getPrimaryNodeId()), cacheMessage, handler);

	}

	@Override
	public CacheWrapper<V> putToRemote(ClusterNode node, CacheMessage<?> message,
			Handler<AbstractInteractMessage> handler) {
		message.setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
		getCluster().getCommunicationSpi().send(node, message, handler);
		return this;
	}

    /**
     * Replicates the supplied entry update to eligible store nodes.
     *
     * @param message entry update to replicate
     * @param withLocal whether to apply the update locally as well
     * @param handler callback for the replication outcome, or {@code null}
     * @return this cache wrapper
     */
    public synchronized CacheWrapper<V> putToRemotes(CacheMessage<V> message, boolean withLocal, Handler<AsyncResult<Void>> handler) {
        Promise<Void> completion = Promise.promise();
        if (handler != null) completion.onComplete(handler);
        try {
            requirePrimaryWritable();
            java.util.Objects.requireNonNull(message.getKey()); java.util.Objects.requireNonNull(message.getValue());
            List<Future> writes = new ArrayList<>();
            List<ClusterNode> targets = getStoreTargets(withLocal);
            if (withLocal && targets.isEmpty()) throw new NoStoreNodeException(getName());
            if (usesAtomicQueuePut(targets)) {
                writes.addAll(commitQueuePut(message, targets));
            } else {
                for (ClusterNode target : targets) {
                    writes.add(Future.<Void>future(result -> {
                        if (target.id().equals(context.id())) {
                            putLocal(message.getKey(), message.getValue());
                            updateNorIndex(target);
                            result.tryComplete();
                        } else {
                            var delivery = getContext().caching().replicationQueue().submit(this, target, replicationPut(message));
                            trackPut(target, delivery, result);
                        }
                    }));
                }
            }
            Futures.join(writes.toArray(new Future[0])).onSuccess(ignored -> completion.tryComplete())
                    .onFailure(completion::tryFail);
        } catch (Exception error) { completion.tryFail(error); }
        return this;
    }

    private boolean usesAtomicQueuePut(List<ClusterNode> targets) {
        return durableStore != null && isLocalPrimary() && this instanceof QueueCache<?> queue
                && queue.getConfig().getQueueSizeMode() == QueueCapacityMode.ACCEPT_NEW
                && queue.getConfig().getMaxSize() > 0
                && getContext().caching().isStoreNode(this)
                && targets.stream().anyMatch(target -> target.id().equals(context.id()));
    }

    private List<Future<Void>> commitQueuePut(CacheMessage<V> message, List<ClusterNode> targets) {
        var replicas = targets.stream().filter(target -> !target.id().equals(context.id())).toList();
        var commit = getContext().caching().replicationQueue().commitPrimaryPut(
                this, message.getKey(), normalizedValue(message.getValue()), replicas, replicationPut(message));
        notifyPut(message.getKey(), commit.previous(), message.getValue());
        updateNorIndex(context);
        List<Future<Void>> writes = new ArrayList<>(replicas.size());
        for (int i = 0; i < replicas.size(); i++) {
            ClusterNode replica = replicas.get(i);
            var delivery = commit.deliveries().get(i);
            writes.add(Future.future(result -> trackPut(replica, delivery, result)));
        }
        return writes;
    }

    private CacheMessage<V> replicationPut(CacheMessage<V> message) {
        return CacheMessage.<V>from(this, message.getKey(), message.getValue()).setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
    }

    private void trackPut(ClusterNode target, Future<AbstractInteractMessage> delivery, Promise<Void> result) {
        delivery.onSuccess(reply -> {
            if (result.tryComplete()) updateNorIndex(target);
        }).onFailure(result::tryFail);
    }

    private static <T> void relay(Promise<T> promise, AsyncResult<T> reply) {
        if (reply.failed()) promise.tryFail(reply.cause());
        else if (reply.succeeded()) promise.tryComplete(reply.result());
    }

    private List<ClusterNode> getStoreTargets(boolean withLocal) {
        return getConfig().getCacheMode() == CacheMode.REPLICATED
                ? getContext().caching().getStoreNodes((Cache<?>) this, withLocal)
                : getContext().caching().getStoreNodes(this, withLocal);
    }

    private void updateNorIndex(ClusterNode target) {
        norInNodes.computeIfAbsent(target.id(), ignored -> new AtomicLong()).incrementAndGet();
    }

	/**
	 * Builds an entry update from the key and value and submits it for replication.
	 *
	 * @param key entry key
	 * @param value entry value
	 * @param widthLocal whether to apply the update locally as well
	 * @param handler callback for the replication outcome, or {@code null}
	 * @return this cache wrapper
	 */
	public CacheWrapper<V> putToRemotes(Object key, V value, boolean widthLocal, Handler<AsyncResult<Void>> handler) {
		CacheMessage<V> cacheMessage = CacheMessage.from(this, key, value);
		cacheMessage.setPrimaryNodeId(getPrimaryNodeId());
		return putToRemotes(cacheMessage, widthLocal, handler);

	}

    /**
     * Starts a replacement snapshot for each eligible remote store and joins their outcomes.
     *
     * @param handler callback receiving completion or a reported snapshot failure
     */
    public synchronized void syncCacheDataToRemotes(Handler<AsyncResult<Void>> handler) {
        List<Future> snapshots = new ArrayList<>();
        for (ClusterNode node : getStoreTargets(false)) snapshots.add(Future.<Void>future(result ->
                replaceSnapshotToRemote(node, reply -> relay(result, reply))));
        Futures.join(snapshots.toArray(new Future[0])).onComplete(joined -> {
            if (handler != null) handler.handle(joined.failed()
                    ? Future.failedFuture(joined.cause()) : Future.succeededFuture());
        });
    }

    synchronized void replaceSnapshotToRemote(ClusterNode node, Handler<AsyncResult<Void>> handler) {
        Promise<Void> completion = Promise.promise();
        if (handler != null) completion.onComplete(handler);
        try {
            if (!getContext().caching().isStoreNode(this))
                throw new IllegalStateException("Primary does not hold an authoritative snapshot for " + getName());
            if (!getContext().caching().isStoreNode(this, node))
                throw new IllegalArgumentException("Snapshot target does not store cache " + getName());
            if (store().size() >= getConfig().getReplication().getMaxPendingEntries())
                throw new IllegalStateException("Snapshot exceeds replication capacity for " + getName());
            List<CacheMessage<?>> snapshot = new ArrayList<>();
            CacheMessage<V> clear = CacheMessage.fromQuery(this, CacheQuery.all());
            clear.setPrimaryNodeId(getPrimaryNodeId()); clear.setReplicationSnapshotClear(true);
            clear.setCode(TcpMessageCode.TCP_COM_CACHE_REMOVE);
            snapshot.add(clear);
            store().forEach((key, value) -> snapshot.add(CacheMessage.from(this, key, value).setCode(TcpMessageCode.TCP_COM_CACHE_PUT)));
            List<Future<AbstractInteractMessage>> deliveries = getContext().caching().replicationQueue().submitBatch(this, node, snapshot);
            Futures.join(deliveries.toArray(new Future[0])).onSuccess(ignored -> completion.tryComplete()).onFailure(completion::tryFail);
        } catch (Exception error) { completion.tryFail(error); }
    }

    synchronized void applyUnorderedSnapshot(List<CacheMessage<?>> snapshot) {
        if (!replicationReceipts.isEmpty()) throw new IllegalStateException("Unordered snapshot would overwrite acknowledged cache replication");
        clearLocal();
        snapshot.forEach(entry -> putLocal(entry.getKey(), entry.getValue()));
    }

    public synchronized void putAllToRemote(ClusterNode node, Handler<AsyncResult<Void>> handler) {
        Promise<Void> completion = Promise.promise();
        if (handler != null) completion.onComplete(handler);
        if (node == null) {
            completion.tryFail(new NullPointerException("Target node is null"));
            return;
        }
        List<Future> writes = new ArrayList<>();
        store().forEach((key, value) -> writes.add(Future.<Void>future(result -> {
            CacheMessage<V> request = CacheMessage.from(this, key, value);
            request.setCode(TcpMessageCode.TCP_COM_CACHE_PUT);
            getContext().caching().replicationQueue().submit(this, node, request)
                    .onSuccess(reply -> result.tryComplete()).onFailure(result::tryFail);
        })));
        Futures.join(writes.toArray(new Future[0])).onSuccess(ignored -> completion.tryComplete())
                .onFailure(completion::tryFail);
    }

    @Override
    public synchronized void putFromRemote(Object key, Object value, Handler<AsyncResult<Void>> handler) {
        Promise<Void> completion = Promise.promise();
        if (handler != null) completion.onComplete(handler);
        try {
            java.util.Objects.requireNonNull(key); java.util.Objects.requireNonNull(value);
            if (getCluster() != null && getConfig().getCacheMode() != CacheMode.LOCAL && isLocalPrimary())
                putToRemotes(key, (V) value, true, reply -> relay(completion, reply));
            else {
                putLocal(key, value);
                completion.tryComplete();
            }
        } catch (Exception error) { completion.tryFail(error); }
    }



    @SuppressWarnings("unchecked")
    private V storeLocal(Object key, Object value) {
        return store().put(key, normalizedValue(value));
    }

    @SuppressWarnings("unchecked")
    private V normalizedValue(Object value) {
        return value instanceof JsonObject json ? (V) compactFactory.fromJsonObjectDeep(json) : (V) value;
    }

    @SuppressWarnings("unchecked")
    private void notifyPut(Object key, V previous, Object value) {
        notifyChange(previous == null ? CacheEventType.CREATED : CacheEventType.UPDATED, key, previous, (V) value);
    }

    private void notifyChange(CacheEventType eventType, Object key, V previous, V value) {
        try {
            invokeListeners(eventType, key, previous, value);
        } catch (RuntimeException observerError) {
            System.getLogger(getClass().getName()).log(System.Logger.Level.ERROR, "Cache observer failed", observerError);
        }
    }

    @Override
    public synchronized V putLocal(Object key, Object value) {
        return putLocal(key, value, List.of());
    }

    /**
     * Stores the replacement and removes the supplied keys before notifying observers.
     *
     * @param key the key to put
     * @param value the value to store
     * @param evictedKeys the local keys to evict
     * @return the previous local value, if any
     */
    protected final synchronized V putLocal(Object key, Object value, List<Object> evictedKeys) {
        if (replicationDisposed) throw new IllegalStateException("Cache is disposed: " + getName());
        requirePrimaryWritable();
        if (!getContext().caching().isStoreNode(this)) return null;
        java.util.Objects.requireNonNull(key); java.util.Objects.requireNonNull(value);
        V stored = normalizedValue(value);
        if (durableStore != null) durableStore.mutate(new CacheDurableStore.Mutation(key, stored, null, false, null, null));
        V previous = store().put(key, stored);
        evictedKeys.forEach(store()::remove);
        for (Object evictedKey : evictedKeys) notifyChange(CacheEventType.REMOVED, evictedKey, null, null);
        notifyPut(key, previous, value);
        return previous;
    }

	@Override
    public synchronized Future<List<Object>> remove(CacheQuery removeQuery) {
        recordCacheWrite();
        Promise<List<Object>> result = Promise.promise();
        result.onSuccess(this::invokeRemoveListenner);
        try {
            if (getCluster() == null || getConfig().getCacheMode() == CacheMode.LOCAL)
                result.tryComplete(removeLocal(removeQuery));
            else if (isLocalPrimary()) { requirePrimaryWritable(); removeToRemotes(removeQuery, reply -> relay(result, reply)); }
            else removeToPrimary(removeQuery, reply -> relay(result, reply));
        } catch (Exception error) { result.tryFail(error); }
        return result;
    }

	private void invokeRemoveListenner(List<Object> removedItems) {
		for (Object k : removedItems) {
			invokeListeners(CacheEventType.REMOVED, k, null, null);
		}
	}

    public synchronized void removeFromRemote(CacheQuery removeQuery, Handler<AsyncResult<List<Object>>> handler) {
        Promise<List<Object>> result = Promise.promise();
        if (handler != null) result.onComplete(handler);
        try {
            if (getCluster() != null && getConfig().getCacheMode() != CacheMode.LOCAL && isLocalPrimary())
                removeToRemotes(removeQuery, reply -> relay(result, reply));
            else result.tryComplete(removeLocal(removeQuery));
        } catch (Exception error) { result.tryFail(error); }
    }

    /**
     * Submits a removal to eligible remote stores using the current primary's authority.
     *
     * @param removeQuery query selecting entries to remove
     * @param handler callback for the removed keys or failure, or {@code null}
     */
    public synchronized void removeToRemotes(CacheQuery removeQuery, Handler<AsyncResult<List<Object>>> handler) {
        Promise<List<Object>> completion = Promise.promise();
        if (handler != null) completion.onComplete(handler);
        try {
            requirePrimaryWritable();
            List<Future> removals = new ArrayList<>();
            List<Future<List<Object>>> results = new ArrayList<>();
            List<ClusterNode> targets = getStoreTargets(true);
            if (targets.isEmpty()) throw new NoStoreNodeException(getName());
            for (ClusterNode target : targets) {
                Future<List<Object>> removal = Future.future(result -> {
                    if (target.id().equals(context.id())) {
                        result.tryComplete(removeLocal(removeQuery));
                    } else {
                        CacheMessage<V> request = CacheMessage.fromQuery(this, removeQuery);
                        request.setPrimaryNodeId(getPrimaryNodeId());
                        request.setCode(TcpMessageCode.TCP_COM_CACHE_REMOVE);
                        getContext().caching().replicationQueue().submit(this, target, request)
                                .onSuccess(reply -> {
                                    if (reply == null) result.tryComplete(List.of());
                                    else completeRemoval(result, reply);
                                }).onFailure(result::tryFail);
                    }
                });
                results.add(removal);
                removals.add(removal);
            }
            Futures.join(removals.toArray(new Future[0])).onSuccess(ignored -> {
                java.util.LinkedHashSet<Object> keys = new java.util.LinkedHashSet<>();
                results.forEach(result -> keys.addAll(result.result()));
                completion.tryComplete(new ArrayList<>(keys));
            }).onFailure(completion::tryFail);
        } catch (Exception error) { completion.tryFail(error); }
    }

    private void completeRemoval(Promise<List<Object>> result, AbstractInteractMessage reply) {
        if (reply.failed()) { result.tryFail(reply.cause()); return; }
        if (!reply.succeeded()) return;
        try {
            result.tryComplete(readResponsePayload(reply));
        } catch (Exception error) { result.tryFail(error); }
    }

    private static <T> T readResponsePayload(AbstractInteractMessage reply) {
        Buffer envelope = reply.getPayload();
        try {
            if (envelope == null || envelope.length() == 0) throw new IllegalStateException("Missing cache response");
            CacheMessage<?> response = SerializationUtils.deserialize(envelope.getBytes());
            Buffer payload = response.getPayload();
            try {
                if (payload == null || payload.length() == 0) throw new IllegalStateException("Missing cache response payload");
                return SerializationUtils.deserialize(payload.getBytes());
            } finally { if (payload != null) payload.release(); }
        } finally { if (envelope != null) envelope.release(); }
    }

    private List<Object> matchingRemovalKeys(CacheQuery query) {
        EvalResult<V> evaluated = CacheQueryEvaluator.<V>newInstance().evaluate(store, query);
        return evaluated.getEntries() == null ? List.of()
                : evaluated.getEntries().stream().map(ResultEntry::getKey).toList();
    }

    private synchronized List<Object> removeLocal(CacheQuery query) {
        requireLocalRemoval();
        List<Object> keys = matchingRemovalKeys(query);
        applyLocalRemoval(keys);
        return keys;
    }

    final synchronized boolean removeLocalKey(Object key) {
        recordCacheWrite();
        requireLocalRemoval();
        if (!store().containsKey(key)) return false;
        applyLocalRemoval(List.of(key));
        notifyChange(CacheEventType.REMOVED, key, null, null);
        return true;
    }

    private void requireLocalRemoval() {
        if (replicationDisposed) throw new IllegalStateException("Cache is disposed: " + getName());
        requirePrimaryWritable();
    }

    private void applyLocalRemoval(List<Object> keys) {
        if (durableStore != null) durableStore.mutate(new CacheDurableStore.Mutation(null, null, keys, false, null, null));
        keys.forEach(store()::remove);
    }

    private void removeToPrimary(CacheQuery query, Handler<AsyncResult<List<Object>>> handler) {
        Promise<List<Object>> result = Promise.promise();
        result.onComplete(handler);
        try {
            CacheMessage<V> request = CacheMessage.fromQuery(this, query);
            request.setPrimaryNodeId(getPrimaryNodeId());
            request.setCode(TcpMessageCode.TCP_COM_CACHE_REMOVE);
            getCluster().getCommunicationSpi().send(cluster.getNodeById(getPrimaryNodeId()), request,
                    reply -> completeRemoval(result, reply));
        } catch (Exception error) { result.tryFail(error); }
    }

	public void updatePrimaryNodeId(String primaryNodeId, List<ClusterNode> remoteNodes) {

		for (ClusterNode entry : remoteNodes) {

			CacheMessage<V> cacheMessage = new CacheMessage<V>();
			cacheMessage.setCacheName(getName());
			cacheMessage.setPrimaryNodeId(getPrimaryNodeId());
			cacheMessage.setLeadership(leadershipMetadata());

			getContext().caching().setCachePrimaryNodeId(entry, cacheMessage, handlerPutCom -> {

			});
		}

	}

	@Override
	public void dispose() {
		try {
			for (ClusterNode entry : getCluster().getRemoteNodes()) {
				CacheMessage<V> cacheMessage = new CacheMessage<V>();
				cacheMessage.setCacheName(getName());
				getContext().caching().disposeCache(entry, cacheMessage, handlerPutCom -> {

				});
			}

			getContext().caching().disposeCache(getName());
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	@Override
	public void clear() {

		removeToPrimary(CacheQuery.all(), hndlr -> {

			if (hndlr.failed()) {
				hndlr.cause().printStackTrace();
			}

		});
		removeLocal(CacheQuery.all());

	}

	/** {@return whether local primary is set} */
	public boolean isLocalPrimary() {
		return getPrimaryNodeId().equals(getCluster().getContext().id());
	}

	@Override
	public String getName() {
		return name;
	}

	/**
	 * Sets the name.
	 *
	 * @param name name
	 */
	public void setName(String name) {
		this.name = name;
	}

	@Override
	public String getPrimaryNodeId() {
		return primaryNodeId;
	}

	@Override
    public synchronized void setPrimaryNodeId(String primaryNodeId) {
        if (primaryHandoff != null) primaryHandoff.changeTo(primaryNodeId);
        else this.primaryNodeId = primaryNodeId;
        if (context != null && context.caching() != null)
            context.caching().replicationQueue().ownershipChanged(this);
    }

    public void setLocalPrimaryNodeId(String primaryNodeId) { setPrimaryNodeId(primaryNodeId); }

	/** {@return the cluster} */
	public Cluster getCluster() {
		return cluster;
	}

	/**
	 * Sets the cluster.
	 *
	 * @param cluster new cluster
	 */
	public void setCluster(Cluster cluster) {
		this.cluster = cluster;
	}

	@Override
    public ConcurrentHashMap<Long, CacheRemoteQueueEntry> getRemoteQueue() {
        return new ConcurrentHashMap<>(remoteQueue); // Inspection cannot mutate delivery ownership.
    }

    ConcurrentHashMap<Long, CacheRemoteQueueEntry> remoteQueueEntries() { return remoteQueue; }

    private final Map<String, CacheDurableStore.Receipt> replicationReceipts = new HashMap<>();
    private long replicationReceiptBytes;

    synchronized Object applyReplication(CacheMessage<?> message) {
        if (message.isDurableReplication() && durableStore == null)
            throw new IllegalStateException("Sender requires a durable replica");
        message.setDurableReceipt(false);
        if (primaryHandoff != null) primaryHandoff.validateReplication(message);
        if (!java.util.Objects.equals(getPrimaryNodeId(), message.getNodeId())
                || !java.util.Objects.equals(getPrimaryNodeId(), message.getPrimaryNodeId()))
            throw new IllegalStateException("Replication sender is no longer the cache primary");
        if (!getContext().caching().isStoreNode(this))
            throw new IllegalStateException("This node does not store cache " + getName());
        if (message.getReplicationSequence() <= 0)
            throw new IllegalArgumentException("Missing replication sequence");
        String stream = java.util.Objects.requireNonNull(message.getReplicationStream());
        CacheDurableStore.Receipt previous = replicationReceipts.get(stream);
        if (previous != null && message.getReplicationSequence() <= previous.sequence()) {
            message.setDurableReceipt(durableStore != null);
            if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_REMOVE)
                return message.getReplicationSequence() == previous.sequence() && previous.code() == message.getCode()
                        ? CacheJournalInput.deserialize(previous.removedKeys()) : List.of();
            return null;
        }
        if (previous == null && replicationReceipts.size() >= getConfig().getReplication().getMaxReceiptStreams())
            throw new IllegalStateException("Replication receipt capacity exceeded for " + getName());
        List<Object> removed = null;
        byte[] receipt = null;
        V previousValue = null;
        V storedValue = null;
        long oldBytes = previous == null || previous.removedKeys() == null ? 0 : previous.removedKeys().length;
        if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_PUT) {
            java.util.Objects.requireNonNull(message.getKey()); java.util.Objects.requireNonNull(message.getValue());
            storedValue = normalizedValue(message.getValue());
        } else if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_REMOVE) {
            removed = message.isReplicationSnapshotClear() ? List.of()
                    : matchingRemovalKeys(java.util.Objects.requireNonNull(message.getQuery()));
            receipt = SerializationUtils.serialize(new ArrayList<>(removed));
            if (receipt.length > getConfig().getReplication().getMaxReceiptBytes() - (replicationReceiptBytes - oldBytes))
                throw new IllegalStateException("Replication receipt byte capacity exceeded for " + getName());
        } else throw new IllegalArgumentException("Unsupported cache replication operation");
        CacheDurableStore.Receipt committed = new CacheDurableStore.Receipt(message.getReplicationSequence(), message.getCode(), receipt);
        if (durableStore != null) durableStore.mutate(new CacheDurableStore.Mutation(message.getKey(),
                storedValue,
                removed, message.isReplicationSnapshotClear(), stream, committed));
        if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_PUT)
            previousValue = store().put(message.getKey(), storedValue);
        else if (message.isReplicationSnapshotClear()) store().clear(); else removed.forEach(store()::remove);
        replicationReceipts.put(stream, committed);
        replicationReceiptBytes += (receipt == null ? 0 : receipt.length) - oldBytes;
        message.setDurableReceipt(durableStore != null);
        if (message.getCode() == TcpMessageCode.TCP_COM_CACHE_PUT)
            notifyPut(message.getKey(), previousValue, message.getValue());
        return removed;
    }

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the context.
	 *
	 * @param context new context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

	@Override
	public ConcurrentHashMap<Object, V> store() {
		return store;
	}

}
