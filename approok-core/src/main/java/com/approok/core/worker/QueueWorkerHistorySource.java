package com.approok.core.worker;

import static java.util.concurrent.TimeUnit.MILLISECONDS;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import com.approok.cache.InfrastructureHistorySampler;
import com.approok.core.telemetry.InfrastructureHistoryConfig;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.type.CacheMode;

/** Owns bounded execution counters for the workers selected by one runtime sampler. */
public final class QueueWorkerHistorySource implements AutoCloseable {
	private final int sampleIntervalMs;
	private final int limit;
	private Map<QueueWorker<?>, Activity> tracked = new IdentityHashMap<>();
	private boolean closed;

	/**
	 * Sets the sampling cadence and bounds the workers included in a batch.
	 *
	 * @param limit the maximum workers to include
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 */
	public QueueWorkerHistorySource(int sampleIntervalMs, int limit) {
		if (limit < 1 || limit > InfrastructureHistoryConfig.MAX_WORKERS_PER_NODE) throw new IllegalArgumentException("Invalid worker history limit");
		this.sampleIntervalMs = sampleIntervalMs;
		this.limit = limit;
	}

	/**
	 * Reads one window from each selected worker and attaches meters to newly discovered workers.
	 *
	 * @param registry the registry to read
	 * @return the worker observation windows and whether the selection was limited
	 */
	public synchronized Batch sample(QueueManager registry) {
		if (closed) return new Batch(List.of(), false);
		var next = new IdentityHashMap<QueueWorker<?>, Activity>();
		var windows = new ArrayList<Window>();
		int examined = 0;
		boolean partial = false;
		for (var worker : registry.registeredWorkers()) {
			if (next.size() == limit || examined++ == limit * 4) {
				partial = true;
				break;
			}
			var executor = worker.getWorkerEventLoopGroup();
			var queue = worker.getQueueCache();
			var cache = queue == null ? null : queue.getCache();
			if (executor == null || executor.isShuttingDown() || cache == null || cache.getConfig() == null) continue;
			if (!InfrastructureHistorySampler.validName(worker.getName())) { partial = true; continue; }
			var activity = tracked.get(worker);
			if (activity == null) {
				activity = new Activity();
				worker.observeHistory(activity);
			} else {
				long freshness = MILLISECONDS.toNanos(2L * Math.max(sampleIntervalMs, Math.min(60_000, worker.getPeriod())));
				long term = cache.getPrimaryTerm();
				var window = activity.take(worker.getName(), worker.instanceId(), cache.getConfig().getCacheMode(), freshness,
						worker.loadIsAuthoritative(cache), term);
				if (window.observedNanos() <= 0 || window.observedNanos() > MILLISECONDS.toNanos(2L * sampleIntervalMs)) partial = true;
				else windows.add(window);
			}
			next.put(worker, activity);
		}
		tracked.keySet().stream().filter(worker -> !next.containsKey(worker)).forEach(worker -> worker.observeHistory(null));
		tracked = next;
		return new Batch(List.copyOf(windows), partial);
	}

	@Override public synchronized void close() {
		closed = true;
		tracked.keySet().forEach(worker -> worker.observeHistory(null));
		tracked.clear();
	}

	/**
	 * Groups the current worker readings and marks whether the worker limit excluded entries.
	 *
	 * @param windows the observed worker activity windows
	 * @param partial whether the reading is incomplete
	 */
	public record Batch(List<Window> windows, boolean partial) {}
	/**
	 * Reports queue worker load and operation counts for one observation window.
	 *
	 * @param name the name of the resource
	 * @param instanceId the identifier of this running instance
	 * @param mode the placement mode of the cache or queue
	 * @param measuredAt the sample time in epoch milliseconds
	 * @param observedNanos the duration of the observation window in nanoseconds
	 * @param waiting the number of operations waiting to start
	 * @param running the number of operations in progress
	 * @param completed the number of completed operations
	 * @param failed whether the operation failed
	 * @param latency the latency measurements for the interval
	 */
	public record Window(String name, String instanceId, CacheMode mode, long measuredAt, long observedNanos,
			Long waiting, Long running, long completed, long failed, long[] latency) {}
	/**
	 * Tracks the queue and worker counts used to calculate load.
	 */
	private record Load(long waiting, long running, long measuredNanos, long primaryTerm) {}

	/**
	 * Accumulates a worker's queue visits and job outcomes between samples.
	 */
	static final class Activity {
		private volatile Load load;
		private long started = System.nanoTime();
		private long completed;
		private long failed;
		private long[] latency = new long[PerformanceTrendCounters.BIN_COUNT];

		void load(long waiting, long running, long primaryTerm) { load = new Load(waiting, running, System.nanoTime(), primaryTerm); }
		void unknownLoad() { load = null; }

		synchronized void record(long nanos, boolean failure) {
			if (failure) failed++;
			else completed++;
			int bin = 0;
			var bounds = PerformanceTrendCounters.UPPER_BOUNDS_MS;
			while (bin < bounds.size() && nanos > MILLISECONDS.toNanos(bounds.get(bin))) bin++;
			latency[bin]++;
		}

		synchronized Window take(String name, String instanceId, CacheMode mode, long freshness, boolean ownsLoad, long primaryTerm) {
			long now = System.nanoTime();
			long wallTime = System.currentTimeMillis();
			var state = load;
			if (state != null && (!ownsLoad || state.primaryTerm() != primaryTerm || now - state.measuredNanos() > freshness)) state = null;
			var window = new Window(name, instanceId, mode, wallTime, now - started,
					state == null ? null : state.waiting(), state == null ? null : state.running(),
					completed, failed, latency);
			started = now;
			completed = 0;
			failed = 0;
			latency = new long[PerformanceTrendCounters.BIN_COUNT];
			return window;
		}
	}

	/**
	 * Tracks one execution until the worker reports its outcome.
	 */
	static final class Execution {
		private final Supplier<Activity> currentActivity;
		private final long started = System.nanoTime();
		private final AtomicBoolean recorded = new AtomicBoolean();

		Execution(Supplier<Activity> currentActivity) { this.currentActivity = currentActivity; }

		void finish(boolean failed) {
			if (!recorded.compareAndSet(false, true)) return;
			var activity = currentActivity.get();
			if (activity != null) activity.record(System.nanoTime() - started, failed);
		}
	}
}
