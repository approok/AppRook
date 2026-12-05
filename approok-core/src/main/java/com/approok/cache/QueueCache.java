package com.approok.cache;


import static com.approok.cache.query.expr.Q.key;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.cluster.Cluster;
import com.approok.core.type.CacheEventType;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;


/**
 * Cache whose values are wrapped in queue entries with sequence numbers assigned on
 * insertion. Use {@link #putVal(Object, Object)} for an ordinary payload and configure
 * capacity and overflow behavior before creating the cache. A new key in a full local
 * queue using {@code ACCEPT_NEW} evicts the oldest entry. Updates use the existing slot.
 * @param <V> queue payload type
 */
public class QueueCache<V> extends Cache<QueueEntry<V>> {

	/** Configuration. */
	protected QueueCacheConfig<V> config;
	private LinkedHashSet<Object> localInsertionOrder;
	private volatile CacheActivity queueActivity;

	void observeQueueActivity(CacheActivity activity) { queueActivity = activity; }

	/**
	 * Creates a queue cache with the supplied cluster and context.
	 *
	 * @param cluster cluster for this operation
	 * @param context context for this operation
	 */
	public QueueCache(Cluster cluster, Context context) {
		super(cluster, context);
	}

	@Override
	public synchronized Future<QueueEntry<V>> put(Object key, QueueEntry<V> value) {
		return enqueue(key, QueueEntry.create(getConfig().ops++, value.getValue()));
	}

	/**
	 * Wraps a payload in a sequenced entry and attempts to insert it.
	 * @param key cache key
	 * @param value queue payload
	 * @return the cache write future, or null when a full queue holds its existing entries
	 */
	public synchronized Future<QueueEntry<V>> putVal(Object key, V value) {
		return enqueue(key, QueueEntry.create(getConfig().ops++, value));
	}

	private Future<QueueEntry<V>> enqueue(Object key, QueueEntry<V> entry) {
		var activity = queueActivity;
		var outcome = checkAndPut(key, entry);
		if (activity != null && outcome != null) outcome.onSuccess(ignored -> {
			// A legacy local put can report success even when this runtime is outside the store group.
			boolean routed = getCluster() != null && getConfig().getCacheMode() != CacheMode.LOCAL;
			if (routed || getContext().caching().isStoreNode(this)) activity.write();
		});
		return outcome;
	}

	@Override
	public synchronized Future<List<Object>> remove(CacheQuery query) {
		var activity = queueActivity;
		var outcome = super.remove(query);
		if (activity != null) outcome.onSuccess(keys -> {
			if (keys != null && !keys.isEmpty()) activity.read(keys.size());
		});
		return outcome;
	}

	/**
	 * Inserts into a local queue, evicting the oldest entries by insertion order as needed.
	 * This operation uses the configured capacity and keeps ordinary queue puts on their
	 * configured policy. A zero-capacity queue drops the incoming entry.
	 * @param key cache key
	 * @param value queue payload
	 * @return number of entries dropped to apply the capacity
	 */
	public synchronized long putValEvictingOldestLocal(Object key, V value) {
		var activity = queueActivity;
		if (getConfig().getCacheMode() != CacheMode.LOCAL || replicationDisposed) {
			throw new IllegalStateException("Evicting local put requires an active local queue: " + getName());
		}
		Objects.requireNonNull(key);
		long capacity = getConfig().getMaxSize();
		if (capacity <= 0 && capacity != -1) {
			return 1;
		}
		ensureLocalInsertionOrder();
		if (capacity > 0 && getSize() >= capacity && !store().containsKey(key)) {
			var evictedKeys = new ArrayList<Object>(1);
			while (getSize() >= capacity) {
				Object oldest = localInsertionOrder.removeFirst();
				if (store().remove(oldest) != null) {
					evictedKeys.add(oldest);
				}
			}
			localInsertionOrder.add(key);
			putLocal(key, QueueEntry.create(getConfig().ops++, value), evictedKeys);
			if (activity != null) activity.write();
			return evictedKeys.size();
		}
		putLocal(key, QueueEntry.create(getConfig().ops++, value));
		if (activity != null) activity.write();
		return 0;
	}

	private void ensureLocalInsertionOrder() {
		if (localInsertionOrder == null || localInsertionOrder.size() != store().size()
				|| (!localInsertionOrder.isEmpty() && !store().containsKey(localInsertionOrder.getFirst()))) {
			localInsertionOrder = new LinkedHashSet<>();
			store().entrySet().stream()
					.sorted(Map.Entry.comparingByValue(Comparator.comparingLong(QueueEntry::getSeqNum)))
					.forEach(entry -> localInsertionOrder.add(entry.getKey()));
		}
	}

	@Override
	public synchronized void invokeListeners(CacheEventType eventType, Object key, QueueEntry<V> oldValue,
			QueueEntry<V> newValue) {
		if (localInsertionOrder != null) {
			if (eventType != CacheEventType.CREATED) {
				localInsertionOrder.remove(key);
			}
			if ((eventType == CacheEventType.CREATED || eventType == CacheEventType.UPDATED)
					&& store().get(key) == newValue) {
				localInsertionOrder.add(key);
			}
		}
		super.invokeListeners(eventType, key, oldValue, newValue);
	}

	@Override
	protected synchronized void clearDurableLocal() {
		super.clearDurableLocal();
		if (localInsertionOrder != null) {
			localInsertionOrder.clear();
		}
	}

	/**
	 * Selects the locally visible entry with the smallest sequence. A local removal
	 * completes before this method returns. Clustered removal is submitted asynchronously.
	 * @return selected entry, or null if the local store is empty
	 */
	public synchronized QueueEntry<V> next() {
		Optional<Entry<Object, QueueEntry<V>>> old = store().entrySet().stream()
				.min(Map.Entry.comparingByValue(Comparator.comparingLong(QueueEntry::getSeqNum)));
		if (old.isEmpty()) return null;

		var entry = old.get();
		if (getCluster() == null || getConfig().getCacheMode() == CacheMode.LOCAL) {
			if (!removeLocalKey(entry.getKey())) return null;
			var activity = queueActivity;
			if (activity != null) activity.read();
		} else {
			remove(key().eq(old).end());
		}
		return entry.getValue();
	}

	/**
	 * Reads a payload from the local store.
	 * @param key cache key
	 * @return stored payload, or null when absent
	 */
	public V getValue(Object key) {
		return super.get(key) == null ? null : super.get(key).getValue();
	}

	/** {@return the future for all key and queue-entry pairs available from the cache} */
	public Future<List<Entry<Object, QueueEntry<V>>>> getAllValues() {
		Promise<List<Entry<Object, QueueEntry<V>>>> promise = Promise.promise();

		getAll(hndlrGet -> {
			if (hndlrGet.succeeded()) {
				promise.tryComplete(hndlrGet.result());
			} else {
				promise.tryFail(hndlrGet.cause());
			}
		});

		return promise;
	}

	/**
	 * Get the queue has an {@link QueueEntry}
	 *
	 * @return whether the entry is present
	 */
	public boolean hasEntry() {
		return getSize() > 0;
	}

	/**
	 * Checks queue capacity and applies the configured overflow policy before accepting a new entry.
	 *
	 * @param key cache entry key
	 * @param value cache entry value
	 * @return outcome of the queue insertion
	 */
	protected Future<QueueEntry<V>> checkAndPut(Object key, QueueEntry<V> value) {

		if (getConfig().maxSize != -1 && getSize() >= getConfig().maxSize) {
			if (getConfig().queueSizeMode == QueueCapacityMode.ACCEPT_NEW
					&& (getCluster() == null || getConfig().getCacheMode() == CacheMode.LOCAL)) {
				return putAcceptNewLocal(key, value);
			}

			switch (getConfig().queueSizeMode) {
			case ACCEPT_NEW: {
				/*
				 * Optional<ConcurrentHashMap.Entry<String, QueueEntry<V>>> old =
				 * 
				 * //remove(val().eq(get))
				 * 
				 * 
				 * store().entrySet().stream()
				 * .min(Map.Entry.comparingByValue(Comparator.comparing(QueueEntry::getSeqNum)))
				 * ; if (old.isPresent()) { remove(old.get().getKey()); return super.put(key,
				 * value); } else { return null; }
				 */
			}
			case CLEAR_ALL:
				clear();
				return super.put(key, value);
			case HOLD_EXISTING:
				return null;
			default:
				return null;

			}

		} else {
			return super.put(key, value);
		}

	}

	private Future<QueueEntry<V>> putAcceptNewLocal(Object key, QueueEntry<V> value) {
		try {
			if (store().containsKey(key) || store().isEmpty()) {
				return super.put(key, value);
			}
			ensureLocalInsertionOrder();
			return Future.succeededFuture(putLocal(key, value, List.of(localInsertionOrder.getFirst())));
		} catch (Exception error) {
			return Future.failedFuture(error);
		}
	}

	/**
	 * Runs a local predicate on each entry's key and unwrapped value.
	 * @param predicate selection logic
	 * @return payloads from the local entries that match
	 */
	public List<V> valQuery(BiPredicate<Object, V> predicate) {
		// TODO Auto-generated method stub
		return super.localQuery((k, v) -> predicate.test(k, v.getValue())).stream().map(m -> m.getValue().getValue())
				.collect(Collectors.toList());
	}

	@SuppressWarnings("unchecked")
	@Override
	public QueueCacheConfig<QueueEntry<V>> getConfig() {
		return (QueueCacheConfig<QueueEntry<V>>) config;
	}

}
