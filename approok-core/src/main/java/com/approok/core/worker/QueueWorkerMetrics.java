package com.approok.core.worker;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.cache.CacheEntryUpdateListener;
import com.approok.core.async.Handler;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.CacheEventType;
import com.approok.core.type.QueueEntryStatus;


import java.io.Serializable;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Collects and exposes measurements for a queue worker.
 *
 * @param <T> the value type
 */
public class QueueWorkerMetrics<T extends AbstractQueueEntry> implements Serializable {

	private static final long serialVersionUID = 1L;

	/** Maximum size. */
	private long maxSize = 100;
	/** Load info. */
	private QueueWorkerLoadInfo loadInfo;
	/** Total from start. */
	private AtomicLong totalFromStart = new AtomicLong();
	/** Avarage. */
	private double avarage = 0;
	/** Maximum. */
	private long max = 0;
	/** Start time. */
	private long startTime;
	/** Queue cache. */
	@JsonIgnore
	private QueueWorkerCache<T> queueCache;
	/** On metrics changed. */
	@JsonIgnore
	private Handler<QueueWorkerMetrics<T>> onMetricsChanged;

	/**
	 * Creates a queue worker metrics with the supplied cache and maximum size.
	 *
	 * @param cache cache for this operation
	 * @param maxSize maximum size for this operation
	 */
	public QueueWorkerMetrics(QueueWorkerCache<T> cache, long maxSize) {
		this.setMaxSize(maxSize);
		this.setQueueCache(cache);
		this.setLoadInfo(new QueueWorkerLoadInfo());
		this.setStartTime(System.currentTimeMillis());
	}

	/** Initializes this queue worker metrics for use. */
	public void init() {

		getQueueCache().getCache().addEntryUpdateListeners(new CacheEntryUpdateListener<T>() {

			@Override
			public void onUpdate(CacheEventType eventType, Object key, T oldVal, T newVal) {
				if (eventType == CacheEventType.CREATED) {
					getTotalFromStart().getAndIncrement();
				}
				
			}
		});

		getQueueCache().getContext().periodic(metricHandler -> {

			long time = System.currentTimeMillis();

			long inProcess = getQueueCache().getSize(QueueEntryStatus.IN_PROCESS);
			long news = getQueueCache().getSize(QueueEntryStatus.NEW);

			this.max = inProcess + news > max ? inProcess + news : max;

			setLoadInfo(QueueWorkerLoadInfo.create(news, inProcess, getQueueCache().getNumberOfFinished().get(),
					getQueueCache().getNumberOfFailed().get(), time));

			this.avarage = Math.round((double) (getTotalFromStart().get() + inProcess + news)
					/ (double) ((System.currentTimeMillis() - getStartTime()) / 1000) * 100.0) / 100.0;

			if (getOnMetricsChanged() != null) {
				getOnMetricsChanged().handle(this);
			}

		}, 100, 1000);
	}

	/**
	 * Encodes the fields of this queue worker metrics as a JSON object.
	 *
	 * @return JSON object containing the serialized fields
	 */
	public JsonObject toJson() {

		synchronized (this) {
			try {
				return new JsonObject(Json.encode(this));
			} catch (Exception e) {
				return new JsonObject();
			}

		}

	}

	/** {@return the total from start} */
	public AtomicLong getTotalFromStart() {
		return totalFromStart;
	}

	/**
	 * Sets the total from start.
	 *
	 * @param totalFromStart new total from start
	 */
	public void setTotalFromStart(AtomicLong totalFromStart) {
		this.totalFromStart = totalFromStart;
	}

	/** {@return the avarage} */
	public double getAvarage() {
		return avarage;
	}

	/**
	 * Sets the avarage.
	 *
	 * @param avarage new avarage
	 */
	public void setAvarage(long avarage) {
		this.avarage = avarage;
	}

	/** {@return the maximum} */
	public long getMax() {
		return max;
	}

	/**
	 * Sets the maximum.
	 *
	 * @param max new maximum
	 */
	public void setMax(long max) {
		this.max = max;
	}

	/** {@return the queue cache} */
	public QueueWorkerCache<T> getQueueCache() {
		return queueCache;
	}

	/**
	 * Sets the queue cache.
	 *
	 * @param queueCache new queue cache
	 */
	public void setQueueCache(QueueWorkerCache<T> queueCache) {
		this.queueCache = queueCache;
	}

	/** {@return the maximum size} */
	public long getMaxSize() {
		return maxSize;
	}

	/**
	 * Sets the maximum size.
	 *
	 * @param maxSize new maximum size
	 */
	public void setMaxSize(long maxSize) {
		this.maxSize = maxSize;
	}

	/** {@return the on metrics changed} */
	public Handler<QueueWorkerMetrics<T>> getOnMetricsChanged() {
		return onMetricsChanged;
	}

	/**
	 * Sets the on metrics changed.
	 *
	 * @param onMetricsChanged callback for the on metrics changed event
	 */
	public void setOnMetricsChanged(Handler<QueueWorkerMetrics<T>> onMetricsChanged) {
		this.onMetricsChanged = onMetricsChanged;
	}

	/** {@return the load info} */
	public QueueWorkerLoadInfo getLoadInfo() {
		return loadInfo;
	}

	/**
	 * Sets the load info.
	 *
	 * @param loadInfo new load info
	 */
	public void setLoadInfo(QueueWorkerLoadInfo loadInfo) {
		this.loadInfo = loadInfo;
	}

	/** {@return the start time} */
	public long getStartTime() {
		return startTime;
	}

	/**
	 * Sets the start time.
	 *
	 * @param startTime new start time
	 */
	public void setStartTime(long startTime) {
		this.startTime = startTime;
	}
}
