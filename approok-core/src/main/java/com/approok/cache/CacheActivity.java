package com.approok.cache;

import java.util.concurrent.atomic.AtomicLong;

/** Operation totals recorded at the caller. Only the sampler reads and advances the baseline. */
final class CacheActivity {
	private final AtomicLong reads = new AtomicLong();
	private final AtomicLong writes = new AtomicLong();
	private long measuredAt;
	private long lastReads;
	private long lastWrites;

	CacheActivity(long now) { measuredAt = now; }

	void read() { reads.incrementAndGet(); }
	void read(long amount) { reads.addAndGet(amount); }
	void write() { writes.incrementAndGet(); }

	Window sample(long now) {
		long readTotal = reads.get();
		long writeTotal = writes.get();
		var window = new Window(now - measuredAt, readTotal - lastReads, writeTotal - lastWrites);
		measuredAt = now;
		lastReads = readTotal;
		lastWrites = writeTotal;
		return window;
	}

	/**
	 * Reports cache reads and writes accumulated during the measured interval.
	 */
	record Window(long nanos, long reads, long writes) {}
}
