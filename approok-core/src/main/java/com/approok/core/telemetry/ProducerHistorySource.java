package com.approok.core.telemetry;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import com.approok.core.Context;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Samples the existing producer state and derives deltas only within one pool counter epoch. */
public final class ProducerHistorySource implements AutoCloseable {
	private static final Baseline CLOSED = new Baseline(null, null, 0, null);
	private final long maxWindowNanos;
	private final AtomicReference<Baseline> previous = new AtomicReference<>();

	/**
	 * Sets the sampling interval used to recognize gaps between producer readings.
	 *
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 */
	public ProducerHistorySource(int sampleIntervalMs) {
		maxWindowNanos = TimeUnit.MILLISECONDS.toNanos(2L * sampleIntervalMs);
	}

	/**
	 * Returns a measured producer sample when the runtime has a telemetry pool.
	 *
	 * @param context the AppRook runtime context
	 * @return the backlog and any completed observation window, or {@code null} if the producer is
	 *     unavailable
	 */
	public Reading sample(Context context) {
		return sample(WiTelemetry.get(context));
	}

	Reading sample(WiTelemetryPool pool) {
		if (previous.get() == CLOSED) return null;
		if (pool == null) {
			previous.updateAndGet(baseline -> baseline == CLOSED ? CLOSED : null);
			return null;
		}
		var state = pool.health();
		return observe(pool, state, System.nanoTime(), System.currentTimeMillis());
	}

	Reading observe(WiTelemetryPool pool, WiTelemetryPool.State state, long nanos, long at) {
		var baseline = previous.get();
		if (baseline == CLOSED) return null;
		var drops = state.drops();
		var counters = new long[]{state.submittedRecords(), drops.queueRecords(), drops.queueBytes(), drops.batchBytes(),
				drops.recordEncoding(), drops.batchEncoding(), drops.submission()};
		boolean newEpoch = baseline == null || baseline.pool() != pool;
		long dropped = 0;
		if (!newEpoch) {
			for (int i = 0; i < counters.length; i++) {
				long delta = counters[i] - baseline.counters()[i];
				if (delta < 0) {
					newEpoch = true;
					break;
				}
				if (i > 0) dropped += Math.min(delta, Long.MAX_VALUE - dropped);
			}
		}
		String instanceId = newEpoch ? UUID.randomUUID().toString() : baseline.instanceId();
		long elapsed = newEpoch ? 0 : nanos - baseline.nanos();
		var window = elapsed > 0 && elapsed <= maxWindowNanos
				? new Window(elapsed, counters[0] - baseline.counters()[0], dropped) : null;
		if (!previous.compareAndSet(baseline, new Baseline(pool, instanceId, nanos, counters))) return null;
		return new Reading(instanceId, at, state.pendingRecords(), pool.getConfig().getMaxPoolSize(), window);
	}

	/** Releases the baseline and prevents an in-flight pool snapshot from restoring it. */
	@Override public void close() { previous.set(CLOSED); }

	/**
	 * Holds the previous producer observation for computing changes.
	 */
	private record Baseline(WiTelemetryPool pool, String instanceId, long nanos, long[] counters) {}
	/**
	 * Reports how many records were submitted or dropped during an observed interval.
	 *
	 * @param observedNanos the duration of the observation window in nanoseconds
	 * @param submitted the number of submitted records during the interval
	 * @param dropped the number of dropped items
	 */
	public record Window(long observedNanos, long submitted, long dropped) {}
	/**
	 * Reports the producer backlog and an optional observation window.
	 *
	 * @param instanceId the identifier of this running instance
	 * @param measuredAt the sample time in epoch milliseconds
	 * @param depth the number of records currently queued
	 * @param capacity the maximum number of entries the buffer can hold
	 * @param rates the operation rate snapshots
	 */
	public record Reading(String instanceId, long measuredAt, int depth, int capacity,
			@JsonInclude(JsonInclude.Include.NON_NULL) Window rates) {}
}
