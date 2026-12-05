package com.approok.core.worker;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.query.eval.ResultEntry;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.cache.query.model.OrderBy;
import com.approok.cache.query.model.PathRef;
import com.approok.cache.query.model.SortDir;

import static com.approok.cache.query.expr.Q.*;
import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.type.QueueEntryStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map.Entry;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Cache-backed entry storage used by a queue worker.
 *
 * @param <T> the value type
 */
public class QueueWorkerCache<T extends AbstractQueueEntry> {

	private Cache<T> cache;
	private Context context;
	private String cacheName;
	private CacheConfig<T> cacheConfig;
	private final AtomicLong order = new AtomicLong();
	private AtomicLong numberOfFinished = new AtomicLong();
	private AtomicLong numberOfFailed = new AtomicLong();

	/** Creates a queue worker cache with no entries supplied. */
	public QueueWorkerCache() {

	}

	/**
	 * Creates a queue worker cache with the supplied contex and cache configuration.
	 *
	 * @param contex contex for this operation
	 * @param cacheConfiguration cache configuration for this operation
	 */
	public QueueWorkerCache(Context contex, CacheConfig<T> cacheConfiguration) {
		this.setContext(contex);
		this.setCacheConfig(cacheConfiguration);
	}

	/**
	 * Creates a queue worker cache from the supplied input.
	 *
	 * @param <T> cache value type
	 * @param cache cache for this operation
	 * @return the resulting queue worker cache
	 */
	public static <T extends AbstractQueueEntry> QueueWorkerCache<T> of(Cache<T> cache) {

		QueueWorkerCache<T> result = new QueueWorkerCache<T>();
		result.setCache(cache);
		return result;

	}

	/**
	 * Initializes this queue worker cache for use.
	 *
	 * @param handlerInit callback for the handler init event
	 */
	public void init(Handler<QueueWorkerCache<T>> handlerInit) {

		if (getCacheConfig() != null) {
			getContext().caching().createOrGetCache(getCacheConfig(), hndlr -> {
				setCache(hndlr);
				handlerInit.handle(QueueWorkerCache.this);
			});
		}

	}

	/**
	 * Take newest Queue Entry
	 * <p>
	 * if Queue is empty return null
	 *
	 * @return future for the t result
	 */
	public Future<ResultEntry<T>> takeNewest() {

		Promise<ResultEntry<T>> promise = Promise.promise();

		CacheQuery query = val("status").eq(QueueEntryStatus.NEW).end().minBy("order");

		cache.query(query,

				hndlrGet -> {

					if (hndlrGet.succeeded()) {
						promise.tryComplete(hndlrGet.result() == null || hndlrGet.result().getEntries() == null || hndlrGet.result().getEntries().size() == 0 ? null
								: hndlrGet.result().getEntries().get(0));
						return;
					} else {
						promise.tryFail(hndlrGet.cause());
					}

				});

		return promise;

	}

	/**
	 * Take the given number of newest Queue Entries
	 *
	 * @param takeSize Size of the result entries
	 * @return future for the t result
	 */
	public Future<List<ResultEntry<T>>> takeNewest(int takeSize) {

		Promise<List<ResultEntry<T>>> promise = Promise.promise();
		CacheQuery query = val("status").eq(QueueEntryStatus.NEW).end().orderBy(new OrderBy(PathRef.parseValue("order"), SortDir.ASC)).limit(takeSize);

		cache.query(query, hndlrGet -> {

			if (hndlrGet.succeeded()) {
				try {
					List<ResultEntry< T>> result = new ArrayList<ResultEntry< T>>();
					result.addAll(hndlrGet.result().getEntries()); 
					promise.tryComplete(result);
				} catch (Exception e) {
					promise.tryFail(e);
				}

			} else {
				promise.tryFail(hndlrGet.cause());
			}
		});
		return promise;
	}

	/**
	 * Get the all Queue Entries
	 *
	 * @return the all
	 */
	public Future<List<ResultEntry<T>>> getAll() {

		Promise<List<ResultEntry<T>>> promise = Promise.promise();

		getCache().getAll(hndlrGet -> {

			if (hndlrGet.succeeded()) {

                try {
                List<ResultEntry<T>> cacheMoveQueue = getCache().getAllLocale().getEntries();
				cacheMoveQueue.sort((a1, a2) -> Long.compare(a1.getValue().getOrder(), a2.getValue().getOrder()));

                promise.tryComplete(cacheMoveQueue);
                } catch (Exception error) { promise.tryFail(error); }
			} else {
				promise.tryFail(hndlrGet.cause());
			}

		});

		return promise;
	}

	/**
	 * Get the all Queue Entries
	 *
	 * @param status status for this operation
	 * @return the all
	 */
	public List<Entry<Object, T>> getAll(QueueEntryStatus status) {

		List<Entry<Object, T>> cacheMoveQueue = getCache().localQuery((k, v) -> v.getStatus().equals(status));

		cacheMoveQueue.sort((a1, a2) -> Long.compare(a1.getValue().getOrder(), a2.getValue().getOrder()));

		return cacheMoveQueue;

	}

	/**
	 * Get the number of given state {@link QueueEntryStatus} entries
	 *
	 * @param status status for this operation
	 * @return the size
	 */
	public int getSize(QueueEntryStatus status) {

		return getCache().localQuery((k, v) -> v.getStatus().equals(status)).size();

	}

	LocalLoad sampleLoad() {
		// Custom caches can define their own counts or filter the local query.
		if (getClass() == QueueWorkerCache.class) {
			var local = getCache();
			if (local.getClass() == Cache.class) {
				return localLoad(local);
			}
		}
		long running = getSize(QueueEntryStatus.IN_PROCESS);
		return new LocalLoad(getSize(QueueEntryStatus.NEW), running);
	}

	/** Samples both active states in a single pass over this node's store. */
	static LocalLoad localLoad(Cache<?> cache) {
		long waiting = 0;
		long running = 0;
		for (Object value : cache.store().values()) {
			if (value instanceof AbstractQueueEntry entry) {
				var status = entry.getStatus();
				if (status == QueueEntryStatus.NEW) waiting++;
				else if (status == QueueEntryStatus.IN_PROCESS) running++;
			}
		}
		return new LocalLoad(waiting, running);
	}

	record LocalLoad(long waiting, long running) {}

	/**
	 * Sets the entry status.
	 *
	 * @param queueEntry queue entry for this operation
	 * @param status status for this operation
	 */
	public void setEntryStatus(T queueEntry, QueueEntryStatus status) {

		queueEntry.setStatus(status);
		getCache().put(queueEntry.getId(), queueEntry);
	}

	/**
	 * Add an Entry to the queue
	 * <p>
	 * Entry order will be automatically set
	 *
	 * @param queueEntry queue entry for this operation
	 */
	public void put(T queueEntry) {
		queueEntry.setOrder(order.incrementAndGet());
		getCache().put(queueEntry.getId(), queueEntry);
	}

	/**
	 * Same as {@link #put(AbstractQueueEntry)} but with custom entry order
	 *
	 * @param queueEntry queue entry for this operation
	 * @param order order for this operation
	 */
	public void put(T queueEntry, long order) {
		queueEntry.setOrder(order);
		getCache().put(queueEntry.getId(), queueEntry);
	}

	/**
	 * Remove the given queueEntry in the {@link #QueueWorkerCache()}
	 *
	 * @param queueEntry queue entry for this operation
	 */
	public void remove(T queueEntry) {
		try {
			getCache().store().remove(queueEntry.getId());
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Remove all entries in the {@link #QueueWorkerCache()}
	 */
	public void removeAll() {
		try {
			getCache().clear();
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/** {@return the cache} */
	public Cache<T> getCache() {
		return cache;
	}

	/**
	 * Sets the cache.
	 *
	 * @param cache new cache
	 */
	public void setCache(Cache<T> cache) {
		this.cache = cache;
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

	/** {@return the registered cache name} */
	public String getCacheName() {
		return cacheName;
	}

	/**
	 * Sets the registered cache name.
	 *
	 * @param cacheName registered cache name
	 */
	public void setCacheName(String cacheName) {
		this.cacheName = cacheName;
	}

	/** {@return the cache configuration} */
	public CacheConfig<T> getCacheConfig() {
		return cacheConfig;
	}

	/**
	 * Sets the cache configuration.
	 *
	 * @param cacheConfig cache configuration
	 */
	public void setCacheConfig(CacheConfig<T> cacheConfig) {
		this.cacheConfig = cacheConfig;
	}

	/** {@return the number of finished} */
	public AtomicLong getNumberOfFinished() {
		return numberOfFinished;
	}

	/**
	 * Sets the number of finished.
	 *
	 * @param numberOfFinished new number of finished
	 */
	public void setNumberOfFinished(AtomicLong numberOfFinished) {
		this.numberOfFinished = numberOfFinished;
	}

	/** {@return the number of failed} */
	public AtomicLong getNumberOfFailed() {
		return numberOfFailed;
	}

	/**
	 * Sets the number of failed.
	 *
	 * @param numberOfFailed new number of failed
	 */
	public void setNumberOfFailed(AtomicLong numberOfFailed) {
		this.numberOfFailed = numberOfFailed;
	}

}
