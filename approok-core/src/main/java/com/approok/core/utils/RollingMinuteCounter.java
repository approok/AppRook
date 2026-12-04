package com.approok.core.utils;

import static java.util.concurrent.TimeUnit.SECONDS;

import java.util.Arrays;

/** Counts events in the current one-second bucket and the preceding 59 buckets. Call under the owning lock. */
public final class RollingMinuteCounter {
	/** Number of one-second buckets in the window. */
	public static final int WINDOW_SECONDS = 60;
	private long[] buckets;
	private long lastSecond;
	private long count;

	/** Creates an empty counter. */
	public RollingMinuteCounter() {}

	/**
	 * Records an event using a monotonic time in nanoseconds.
	 *
	 * @param now the time at which to evaluate the window, in epoch milliseconds
	 */
	public void increment(long now) {
		long second = Math.floorDiv(now, SECONDS.toNanos(1));
		if (buckets == null) {
			buckets = new long[WINDOW_SECONDS];
			lastSecond = second;
		}
		advance(second);
		buckets[Math.floorMod(second, WINDOW_SECONDS)]++;
		count++;
	}

	/**
	 * Returns the count at a monotonic time in nanoseconds.
	 *
	 * @param now the time at which to evaluate the window, in epoch milliseconds
	 * @return the number of events in the active rolling window
	 */
	public long count(long now) {
		if (buckets != null) advance(Math.floorDiv(now, SECONDS.toNanos(1)));
		return count;
	}

	private void advance(long second) {
		long elapsed = second - lastSecond;
		if (elapsed >= WINDOW_SECONDS) {
			Arrays.fill(buckets, 0);
			count = 0;
		} else {
			for (long i = 1; i <= elapsed; i++) {
				int slot = Math.floorMod(lastSecond + i, WINDOW_SECONDS);
				count -= buckets[slot];
				buckets[slot] = 0;
			}
		}
		lastSecond = second;
	}
}
