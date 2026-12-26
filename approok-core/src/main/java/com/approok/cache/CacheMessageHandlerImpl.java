package com.approok.cache;

import java.util.List;
import java.util.Map.Entry;
import java.util.stream.Collectors;

import org.apache.commons.lang3.SerializationUtils;

import com.approok.cache.query.eval.CacheQueryEvaluator;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;

/** Dispatches cache requests to a local cache and constructs the corresponding replies. */
public class CacheMessageHandlerImpl implements CacheMessageHandler {

	/** Caching. */
	protected final Caching mCaching;

	/**
	 * Creates a cache message handler with the supplied caching.
	 *
	 * @param caching caching for this operation
	 */
	public CacheMessageHandlerImpl(Caching caching) {
		this.mCaching = caching;
	}

	@Override
	public void syncRequest(AbstractInteractMessage message, Handler<AsyncResult<CacheSyncHolder>> handler) {

		try {
			String requesterNodeId = null;
			try {
				requesterNodeId = message != null ? message.getNodeId() : null;
			} catch (Exception ignore) {
			}

			List<Entry<String, WiCache<?>>> primaryCaches = mCaching.getPrimaryCaches();
			mCaching.getContext().logger().info("[CACHE-SYNC][SYNC_REQUEST] fromNodeId=" + requesterNodeId
					+ " primaryCacheCount=" + (primaryCaches != null ? primaryCaches.size() : -1));

			if (primaryCaches != null && primaryCaches.size() > 0) {

                CacheSyncHolder payload = new CacheSyncHolder();
                payload.setStreamedSnapshot(true);

				for (Entry<String, WiCache<?>> cache : primaryCaches) {
					try {
						String cacheName = cache != null && cache.getValue() != null ? cache.getValue().getName() : "<null>";
						mCaching.getContext().logger().info("[CACHE-SYNC][SYNC_REQUEST] preparing cache=" + cacheName);
						payload.getCacheInfo().add(cache.getValue().toJsonObject().encode());
						syncCacheEntries(cache, requesterNodeId);
					} catch (Exception e) {
						mCaching.getContext().logger().error(
								"[CACHE-SYNC][SYNC_REQUEST] error while preparing primary cache entry. requesterNodeId="
										+ requesterNodeId + " cache=" + (cache != null ? cache.getKey() : "<null>"));
						mCaching.getContext().logger().error(e);
						throw e;
					}
				}

				handler.handle(Future.succeededFuture(payload));
			} else {
				// no primary caches - return empty sync holder
				handler.handle(Future.succeededFuture());
			}
		} catch (Exception e) {
			mCaching.getContext().logger().error("[CACHE-SYNC][SYNC_REQUEST] FAILED -> " + e.getMessage());
			mCaching.getContext().logger().error(e);
			handler.handle(Future.failedFuture(e));
		}

	}

    private void syncCacheEntries(Entry<String, WiCache<?>> cache, String requesterNodeId) {
        mCaching.getContext().runOnContext(ignored -> {
            try {
                com.approok.core.cluster.ClusterNode requester = mCaching.getCluster().getNodes().get(requesterNodeId);
                if (requester == null) throw new IllegalStateException("Cache sync requester is no longer a cluster member");
                // All clients need definitions; only store members receive the CLEAR + PUT snapshot.
                if (!mCaching.isStoreNode(cache.getValue(), requester)) return;
                ((CacheWrapper<?>) cache.getValue()).replaceSnapshotToRemote(requester, reply -> {
                    if (reply.failed()) mCaching.getContext().logger().error(reply.cause());
                });
            } catch (Exception error) { mCaching.getContext().logger().error(error); }
        });
    }

	@Override
	public void syncResponse(CacheSyncHolder message, Handler<AsyncResult<Void>> handler) {

		try {
			mCaching.getContext().logger().info("[CACHE-SYNC][SYNC_RESPONSE] received. hasPayload=" + (message != null)
					+ " cacheInfoCount=" + (message != null && message.getCacheInfo() != null ? message.getCacheInfo().size() : -1)
					+ " entryCount=" + (message != null && message.getEntries() != null ? message.getEntries().size() : -1));
			// The remote node may have not any primary cache
			if (message != null) {
				for (String cacheInfo : message.getCacheInfo()) {

					JsonObject jCacheInfo = new JsonObject(cacheInfo);
                    requireLegacyPlacement(jCacheInfo);
					String cacheName = jCacheInfo.getString("name");
					mCaching.getContext().logger().info("[CACHE-SYNC][SYNC_RESPONSE] applying cache=" + cacheName);

					if (mCaching.getCaches().get(cacheName) == null) {
						createCacheFromJson(jCacheInfo);
						mCaching.getContext().logger().info("[CACHE-SYNC][SYNC_RESPONSE] created missing cache=" + cacheName);
					}

					final WiCache<?> localCache = mCaching.getCaches().get(cacheName);

					if (localCache == null) {
						mCaching.getContext().logger().error("[CACHE-SYNC][SYNC_RESPONSE] local cache is null for cacheName=" + cacheName);
						continue;
					}
                    if (jCacheInfo.getString("leadership") != null || jCacheInfo.getString("primaryNodeId") != null)
                        applyLeadership((CacheWrapper<?>) localCache, jCacheInfo);
                    if (message.isStreamedSnapshot()) continue; // Only the ordered outbox may replace its data.

					List<CacheMessage<?>> entries = message.getEntries().stream()
							.filter(p -> p.getCacheName().equals(localCache.getName())).collect(Collectors.toList());

					mCaching.getContext().logger().info("[CACHE-SYNC][SYNC_RESPONSE] cache=" + cacheName + " entries="
							+ (entries != null ? entries.size() : -1));

                    ((CacheWrapper<?>) localCache).applyUnorderedSnapshot(entries);

					mCaching.getContext().logger().info("Cache synchronized->" + localCache);
				}
				handler.handle(Future.succeededFuture());
			} else {
				handler.handle(Future.succeededFuture());
			}

		} catch (Exception e) {
			mCaching.getContext().logger().error("[CACHE-SYNC][SYNC_RESPONSE] FAILED -> " + e.getMessage());
			mCaching.getContext().logger().error(e);
			handler.handle(Future.failedFuture(e));
		}

	}

    @Override
    public void create(AbstractInteractMessage message, Handler<AsyncResult<Void>> handler) {
        com.approok.core.async.Promise<Void> completion = com.approok.core.async.Promise.promise();
        completion.onComplete(handler);
        Buffer payload = null;
        try {
            payload = message.getPayload();
            JsonObject info = payload.toJsonObject();
            requireLegacyPlacement(info);
            WiCache<?> cache = mCaching.getCaches().get(info.getString("name"));
            if (cache != null) applyLeadership((CacheWrapper<?>) cache, info);
            else createCacheFromJson(info);
            completion.tryComplete();
        } catch (Exception error) { completion.tryFail(error); }
        finally { if (payload != null) payload.release(); }
    }

    private static void requireLegacyPlacement(JsonObject info) {
        JsonObject config = info.getJsonObject("config");
        JsonObject partitioning = config == null ? null : config.getJsonObject("partitioning");
        if (partitioning != null && partitioning.getBoolean("enabled", false))
            throw new UnsupportedOperationException("Partitioned cache activation is unavailable");
    }

    @Override
    public void aggregate(AbstractInteractMessage message,
            Handler<AsyncResult<com.approok.cache.query.aggregate.ScalarAggregateResult>> handler) {
        mCaching.aggregates().receive(message, handler);
    }

	@Override
	public void query(CacheMessage<?> cacheMessage, Handler<AsyncResult<Void>> handler) {
		com.approok.core.async.Promise<Void> result = com.approok.core.async.Promise.promise();
		result.onComplete(handler);
		try {
			WiCache<Object> cache = mCaching.getCache(cacheMessage.getCacheName());
			if (cache == null) throw new IllegalStateException("Cache not found: " + cacheMessage.getCacheName());
			CacheQuery query = cacheMessage.getQuery();
			EvalResult<Object> queryResult = CacheQueryEvaluator.<Object>newInstance()
					.evaluate(cache.store(), query == null ? CacheQuery.all() : query);
			EvalResult<?> transport = TelemetryCacheWire.NAME.equals(cache.getName())
					? TelemetryCacheWire.mapRows(queryResult, TelemetryCacheWire::encode) : queryResult;
			Buffer buffer = Buffer.buffer(SerializationUtils.serialize(transport));
			try { cacheMessage.setPayload(buffer); } finally { buffer.release(); }
			result.tryComplete();
		} catch (Exception e) {
			result.tryFail(e);
		}
	}

	@SuppressWarnings("unchecked")
	private void createCacheFromJson(JsonObject cacheInfo) {
		try {
			QueueCacheConfig<Object> queueCacheConfig = null;
			CacheConfig<Object> cacheConfig = null;
			if (cacheInfo.getString("type").equals(Cache.class.getName())) {
				cacheConfig = Json.decodeValue(cacheInfo.getJsonObject("config").encode(), CacheConfig.class);
				Cache<Object> cache = new Cache<Object>(mCaching.getCluster(), mCaching.getContext());
				cache.setName(cacheInfo.getString("name"));
				cache.setPrimaryNodeId(cacheInfo.getString("primaryNodeId"));
				cache.config = cacheConfig;
				cache.initialLeadership = cacheInfo.getString("leadership");
				mCaching.addCache(cache);
			} else if (cacheInfo.getString("type").equals(QueueCache.class.getName())) {
				queueCacheConfig = Json.decodeValue(cacheInfo.getJsonObject("config").encode(), QueueCacheConfig.class);
				QueueCache<Object> cache = new QueueCache<Object>(mCaching.getCluster(),
						mCaching.getContext());
				cache.setName(cacheInfo.getString("name"));
				cache.setPrimaryNodeId(cacheInfo.getString("primaryNodeId"));
				cache.config = queueCacheConfig;
				cache.initialLeadership = cacheInfo.getString("leadership");
                mCaching.addCache(cache);
            } else throw new IllegalArgumentException("Unsupported cache type: " + cacheInfo.getString("type"));
        } catch (Exception error) {
            throw new IllegalArgumentException("Invalid cache definition: " + cacheInfo.getString("name"), error);
        }

	}

    @Override
    public void put(CacheMessage<?> message, Handler<AsyncResult<Void>> handler) {
        com.approok.core.async.Promise<Void> result = com.approok.core.async.Promise.promise();
        result.onComplete(handler);
        try {
            WiCache<?> cache = mCaching.getCache(message.getCacheName());
            if (cache == null) throw new IllegalStateException("Cache not found: " + message.getCacheName());
            if (message.getReplicationStream() != null) {
                ((CacheWrapper<?>) cache).applyReplication(message);
                result.tryComplete();
            } else cache.putFromRemote(message.getKey(), message.valueForPut(), reply -> {
                if (reply.failed()) result.tryFail(reply.cause());
                else if (reply.succeeded()) result.tryComplete();
            });
        } catch (Exception error) { result.tryFail(error); }
    }

    private void applyLeadership(CacheWrapper<?> cache, JsonObject info) {
        String leadership = info.getString("leadership");
        if (cache.primaryHandoff != null && leadership != null) cache.primaryHandoff.accept(CachePrimaryHandoff.decode(leadership));
        else {
            String nodeId = java.util.Objects.requireNonNull(info.getString("primaryNodeId"));
            requireVersionedOwner(cache, nodeId); cache.setPrimaryNodeId(nodeId);
        }
    }
    private void requireVersionedOwner(CacheWrapper<?> cache, String nodeId) {
        if (cache.primaryHandoff != null && cache.primaryHandoff.state.identity != null
                && !java.util.Objects.equals(cache.getPrimaryNodeId(), nodeId))
            throw new IllegalStateException("Primary changes require a versioned leadership announcement");
    }

    @Override public void setPrimaryNodeId(CacheMessage<?> message, Handler<AsyncResult<Void>> handler) {
        com.approok.core.async.Promise<Void> result = com.approok.core.async.Promise.promise(); result.onComplete(handler);
        try {
            CacheWrapper<?> cache = (CacheWrapper<?>) mCaching.getCache(message.getCacheName());
            if (cache == null) throw new IllegalStateException("Cache not found");
            if (cache.primaryHandoff != null && message.getLeadership() != null) {
                var authority = CachePrimaryHandoff.decode(message.getLeadership());
                if (!java.util.Objects.equals(message.getNodeId(), authority.nodeId())) throw new IllegalStateException("Primary announcement sender mismatch");
                cache.primaryHandoff.accept(authority);
            } else { requireVersionedOwner(cache, message.getPrimaryNodeId()); cache.setPrimaryNodeId(message.getPrimaryNodeId()); }
            result.tryComplete();
        } catch (Exception error) { result.tryFail(error); }
    }

    @Override public void handoff(CacheMessage<?> message, Handler<AsyncResult<Object>> handler) {
        com.approok.core.async.Promise<Object> result = com.approok.core.async.Promise.promise(); result.onComplete(handler);
        try {
            CacheWrapper<?> cache = (CacheWrapper<?>) mCaching.getCache(message.getCacheName());
            if (cache == null || cache.primaryHandoff == null) throw new IllegalStateException("Durable cache not found");
            Object value = cache.primaryHandoff.handle((CachePrimaryHandoff.Request) message.getValue(), message.getNodeId());
            message.setDurableReceipt(true); result.tryComplete(value);
        } catch (Exception error) { result.tryFail(error); }
    }

    @Override
    public void remove(CacheMessage<?> message, Handler<AsyncResult<List<Object>>> handler) {
        com.approok.core.async.Promise<List<Object>> result = com.approok.core.async.Promise.promise();
        result.onComplete(handler);
        try {
            WiCache<?> cache = mCaching.getCache(message.getCacheName());
            if (cache == null) throw new IllegalStateException("Cache not found: " + message.getCacheName());
            if (message.getReplicationStream() != null)
                result.tryComplete((List<Object>) ((CacheWrapper<?>) cache).applyReplication(message));
            else cache.removeFromRemote(message.getQuery(), reply -> {
                if (reply.failed()) result.tryFail(reply.cause());
                else if (reply.succeeded()) result.tryComplete(reply.result());
            });
        } catch (Exception error) { result.tryFail(error); }
    }

	@Override
	public void setPrimaryNodeId(String cacheName, String PrimaryNodeId, Handler<AsyncResult<Void>> handler) {
		try {
			WiCache<?> cache = mCaching.getCache(cacheName);
			if (cache instanceof CacheWrapper<?> wrapper) requireVersionedOwner(wrapper, PrimaryNodeId);
			cache.setLocalPrimaryNodeId(PrimaryNodeId);
			handler.handle(Future.succeededFuture());
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	@Override
	public void dispose(String cacheName, Handler<AsyncResult<Void>> handler) {
		try {
			mCaching.disposeCache(cacheName);
			handler.handle(Future.succeededFuture());
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	@Override
	public void opsSuccess(AbstractInteractMessage message) {
		// TODO Auto-generated method stub

	}

	@Override
	public void opsFail(AbstractInteractMessage message) {
		// TODO Auto-generated method stub

	}

}
