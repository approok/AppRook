package com.approok.core.eventbus;

import java.util.function.LongSupplier;

import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.ResourcePerformanceCounters.Registration;
import com.approok.core.utils.RollingMinuteCounter;

/** Bounded traffic measurements for one local consumer registration. */
final class ConsumerTraffic {
	static final int WINDOW_SECONDS = RollingMinuteCounter.WINDOW_SECONDS;
	private final long registeredAt = System.currentTimeMillis();
	private final LongSupplier clock;
	private final PerformanceTrendCounters performance;
	private final Registration resourceHistory;
	private final RollingMinuteCounter window = new RollingMinuteCounter();
	private long received;
	private long processed;
	private long errors;
	private long processingNanos;
	private long maxProcessingNanos;
	private long replies;
	private long replyNanos;

	ConsumerTraffic() {
		this(System::nanoTime);
	}

	ConsumerTraffic(LongSupplier clock) {
		this(clock, null);
	}

	ConsumerTraffic(LongSupplier clock, PerformanceTrendCounters performance) {
		this(clock, performance, null);
	}

	ConsumerTraffic(LongSupplier clock, PerformanceTrendCounters performance, Registration resourceHistory) {
		this.clock = clock;
		this.performance = performance;
		this.resourceHistory = resourceHistory;
	}

	void stopPerformance() {
		if (resourceHistory != null) resourceHistory.close();
	}

	long registeredAt() {
		return registeredAt;
	}

	Delivery begin() { return begin(false); }

	synchronized Delivery begin(boolean oneWay) {
		long now = clock.getAsLong();
		window.increment(now);
		received++;
		return new Delivery(this, now, oneWay);
	}

	synchronized ConsumerDiagnostics.Metrics snapshot() {
		return new ConsumerDiagnostics.Metrics(received, processed, errors, window.count(clock.getAsLong()),
				processingNanos, maxProcessingNanos, replies, replyNanos);
	}

	private synchronized void finish(long elapsed) {
		processed++;
		processingNanos += elapsed;
		maxProcessingNanos = Math.max(maxProcessingNanos, elapsed);
	}

	private synchronized void fail() {
		errors++;
	}

	private synchronized void reply(long elapsed) {
		replies++;
		replyNanos += elapsed;
	}

	/**
	 * Tracks one consumer invocation through its reply or completion.
	 */
	static final class Delivery {
		private final ConsumerTraffic owner;
		private final long startedAt;
		private final boolean oneWay;
		private boolean failed;
		private boolean replied;
		private boolean resourceRecorded;

		private Delivery(ConsumerTraffic owner, long startedAt, boolean oneWay) {
			this.owner = owner;
			this.startedAt = startedAt;
			this.oneWay = oneWay;
		}

		void finish() {
			finish(false, false);
		}

		void finish(boolean handlerThrew, boolean outcomeFailed) {
			long elapsed = owner.clock.getAsLong() - startedAt;
			owner.finish(elapsed);
			if (owner.resourceHistory != null && (oneWay || handlerThrew)) recordResource(outcomeFailed || handlerThrew, elapsed);
		}

		synchronized void fail() {
			if (!failed) {
				failed = true;
				owner.fail();
			}
		}

		synchronized void observeReply(boolean failure, boolean terminal) {
			if (failure) fail();
			if (terminal && !replied) {
				replied = true;
				long elapsed = owner.clock.getAsLong() - startedAt;
				owner.reply(elapsed);
				if (owner.performance != null) owner.performance.record(Protocol.EVENTBUS, failure, elapsed);
				if (owner.resourceHistory != null && !oneWay) recordResource(failure, elapsed);
			}
		}

		private synchronized void recordResource(boolean failure, long elapsed) {
			if (resourceRecorded) return;
			resourceRecorded = true;
			owner.resourceHistory.record(failed || failure, elapsed);
		}
	}
}
