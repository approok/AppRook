package com.approok.cache;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.cluster.Cluster;
import com.approok.core.json.JsonObject;
import com.approok.core.type.CacheEventType;

/**
 * Ordinary key-value cache with entry-change listeners. Obtain a configured instance
 * from {@link Caching#createOrGetCache}. Local predicates inspect the current node's
 * store, while the inherited row query can route to a remote store.
 * @param <V> stored value type
 * @author muharrem ugurelli
 */ 
public class Cache<V> extends CacheWrapper< V> {  

	/** Size. */
	protected long size;
	/** Configuration. */
	protected CacheConfig< V> config;
	private List<CacheEntryUpdateListener< V>> entryUpdateListeners;

	/**
	 * Creates a cache attached to the supplied runtime. Assign a name and register the cache before sharing it.
	 *
	 * @param cluster cluster used for distributed operations, or {@code null} for local use
	 * @param context context hosting the cache
	 */
	public Cache(Cluster cluster, Context context) {
		setCluster(cluster);
		setContext(context);
	}

	/**
	 * Creates a cache and assigns its supplied settings. Registration is a separate step.
	 *
	 * @param cluster cluster used for distributed operations, or {@code null} for local use
	 * @param context context hosting the cache
	 * @param config settings for name and placement
	 */
	public Cache(Cluster cluster, Context context, CacheConfig< V> config) {
		setCluster(cluster);
		setContext(context);
	}

	@Override
	public V get(Object key) {
		recordCacheRead();
		return store().get(key);
	}

	/**
	 * Evaluates the supplied predicate synchronously against local keys and values.
	 * @param predicate selection logic
	 * @return collected local matches
	 */
	@Override
	public List<ConcurrentHashMap.Entry<Object, V>> localQuery(BiPredicate<Object, V> predicate) {
		recordCacheRead();
		Map<Object, V> x = store().entrySet().stream().filter(r -> predicate.test(r.getKey(), r.getValue()))
				.collect(Collectors.toMap(ConcurrentHashMap.Entry::getKey, ConcurrentHashMap.Entry::getValue));
		return x.entrySet().stream().collect(Collectors.toList());
	}

	@Override
	public JsonObject toJsonObject() {
		JsonObject cacheInfo = new JsonObject();
		cacheInfo.put("type", getClass());
		cacheInfo.put("name", getName());
		cacheInfo.put("config", getConfig());
		cacheInfo.put("primaryNodeId", getPrimaryNodeId());
		cacheInfo.put("leadership", leadershipMetadata());
		return cacheInfo;
	}

	@Override
	public Future<V> put(Object key, V value) {
		return super.put(key, value);
	}

	@Override
	public Future<List<Object>> remove(CacheQuery removeQuery) {
		return super.remove(removeQuery);
	}
	

	@Override
	public void invokeListeners(CacheEventType eventType, Object key, V oldVal, V newVal) {
		if (getEntryUpdateListeners() != null) {
			for (CacheEntryUpdateListener< V> listener : entryUpdateListeners) {
				listener.onUpdate(eventType, key, oldVal, newVal); 
			}
		}
	}

	/** Clears the store on this node when it belongs to the cache's store group. */
	@Override
	public void clear() {
		recordCacheWrite();
		if (getContext().caching().isStoreNode(this)) {
			clearDurableLocal();
		}
		//remove(QueryExpr.ALL);

	}

	/** Clears this node's backing store through the local mutation path. */
	public void clearLocal() {
		if (store()!= null) {
			clearDurableLocal();
		}
	}

	@Override
	public String toString() {
		return "[cacheName=" + getName() + ", primaryNodeId=" + getPrimaryNodeId() + ",cacheType="
				+ getConfig().getCacheMode() + ", size=" + store().size() + "]";
	}

	@Override
	public long getSize() {
		return store().size();
	}

	@Override
	public WiCacheConfig< V> getConfig() {
		return config;
	}

	/**
	 * get the cache entry event listeners
	 *
	 * @return the entry update listeners
	 */
	public List<CacheEntryUpdateListener< V>> getEntryUpdateListeners() {
		return entryUpdateListeners;
	}

	/**
	 * Add an event listener to cache
	 *
	 * @param entryUpdateListener entry update listener for this operation
	 */
	public void addEntryUpdateListeners(CacheEntryUpdateListener< V> entryUpdateListener) {
		if (this.entryUpdateListeners == null) {
			this.entryUpdateListeners = new ArrayList<>();
		}
		this.entryUpdateListeners.add(entryUpdateListener);
	}





}
