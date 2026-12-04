package com.approok.core.traffic;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;

import com.approok.core.telemetry.TrendConfig;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Keeps closed, non-overlapping UTC counter intervals available for Management to retry. */
public final class TrafficTrendCounters {
	private static final int MAX_SERIES_PER_BUCKET = 1024;
	private static final int MAX_RETAINED_SERIES = 8192;
	private final LongSupplier clock;
	private final long width;
	private final int retainedBuckets;
	private final long startedAt;
	private final TreeMap<Long, Pending> buckets = new TreeMap<>();
	private int seriesCount;

	/**
	 * Starts counting traffic into UTC buckets at the finest configured resolution.
	 *
	 * @param config the configuration to apply
	 */
	public TrafficTrendCounters(TrendConfig config) {
		this(config, System::currentTimeMillis);
	}

	/**
	 * Starts counting traffic into UTC buckets at the finest configured resolution.
	 */
	TrafficTrendCounters(TrendConfig config, LongSupplier clock) {
		this.clock = clock;
		width = config.tiers().getFirst().widthMs();
		retainedBuckets = (int) (1000L * config.allowedLatenessSeconds() / width) + 3;
		startedAt = clock.getAsLong();
	}

	/**
	 * Builds the cluster topic used to ask one node for its traffic trend buckets.
	 *
	 * @param nodeId the node identifier
	 * @return the node's traffic trend topic
	 */
	public static String topic(String nodeId) { return nodeId + "-traffic-trends"; }
	/**
	 * Rounds a timestamp down to the UTC bucket that contains it.
	 *
	 * @param ms the timestamp in epoch milliseconds
	 * @param width the positive bucket width in milliseconds
	 * @return the bucket start in epoch milliseconds
	 */
	public static long bucketStart(long ms, long width) { return Math.floorDiv(ms, width) * width; }

	/**
	 * Accounts for one positive observation at its source.
	 *
	 * @param series the identity of the counter being recorded or reported
	 * @param amount the positive amount to add to the counter
	 */
	public synchronized void record(Series series, long amount) {
		long now = clock.getAsLong();
		if (now < startedAt || amount <= 0) return;
		long start = bucketStart(now, width);
		trim(start);
		Pending bucket = buckets.computeIfAbsent(start, ignored -> new Pending());
		long count = bucket.counts.getOrDefault(series, 0L);
		if (count == 0) {
			if (seriesCount >= MAX_RETAINED_SERIES || bucket.counts.size() >= MAX_SERIES_PER_BUCKET) {
				if (!bucket.partial) { bucket.partial = true; bucket.revision++; }
				return;
			}
			seriesCount++;
		}
		if (amount > Long.MAX_VALUE - count) {
			bucket.partial = true;
			bucket.counts.put(series, Long.MAX_VALUE);
		} else {
			bucket.counts.put(series, count + amount);
		}
		bucket.revision++;
	}

	/**
	 * Returns closed buckets, including empty observations for periods covered by this process.
	 *
	 * @param nodeId the node identifier
	 * @param range the time range to report
	 * @return closed buckets overlapping the requested range
	 */
	public synchronized Report report(String nodeId, Range range) {
		if (range == null || range.fromMs() < 0 || range.toMs() <= range.fromMs()
				|| range.fromMs() % width != 0 || range.toMs() % width != 0
				|| range.toMs() - range.fromMs() > retainedBuckets * width) {
			throw new IllegalArgumentException("Invalid traffic trend report range");
		}
		long current = bucketStart(clock.getAsLong(), width);
		long earliest = trim(current);
		long from = Math.max(range.fromMs(), Math.max(earliest, bucketStart(startedAt, width)));
		long to = Math.min(range.toMs(), current);
		var result = new ArrayList<Bucket>();
		for (long start = from; start < to; start += width) {
			Pending bucket = buckets.get(start);
			long covered = start + width - Math.max(startedAt, start);
			result.add(new Bucket(start, bucket == null ? 0 : bucket.revision, covered,
					covered < width || bucket != null && bucket.partial, bucket == null ? List.of() : bucket.counts.entrySet()
							.stream().map(entry -> new Count(entry.getKey(), entry.getValue())).toList()));
		}
		return new Report(nodeId, (int) (width / 1000), result);
	}

	private long trim(long current) {
		long earliest = current - (retainedBuckets - 1L) * width;
		while (!buckets.isEmpty() && buckets.firstKey() < earliest) seriesCount -= buckets.pollFirstEntry().getValue().counts.size();
		return earliest;
	}

	/**
	 * Accumulates observations and revision information until a bucket can be reported.
	 */
	private static final class Pending {
		private final Map<Series, Long> counts = new HashMap<>();
		private long revision;
		private boolean partial;
	}

	/**
	 * Identifies what a traffic or performance counter measures.
	 */
	public enum Metric {
		/**
		 * HTTP traffic between nodes.
		 */
		HTTP,
		/**
		 * Event bus traffic between nodes.
		 */
		EVENTBUS,
		/**
		 * TCP traffic between nodes.
		 */
		TCP,
		/**
		 * Requests received by the gateway.
		 */
		GATEWAY_REQUESTS,
		/**
		 * HTTP request counts and timing measurements.
		 */
		HTTP_PERFORMANCE,
		/**
		 * Event bus counts and timing measurements.
		 */
		EVENTBUS_PERFORMANCE
	}
	/**
	 * Identifies one counter across time buckets. Protocol performance series can also identify a
	 * component or resource.
	 *
	 * @param metric the kind of observation represented by the series
	 * @param fromNodeId the identifier of the sending node
	 * @param toNodeId the identifier of the receiving node
	 * @param countryCode the country group for gateway counts, or {@code null} when not applicable
	 * @param component the counter or latency component, or {@code null} for an unqualified series
	 * @param resource the resource associated with the series, or {@code null} for an aggregate
	 */
	public record Series(Metric metric, String fromNodeId, String toNodeId, String countryCode,
			@JsonInclude(JsonInclude.Include.NON_NULL) Integer component,
			@JsonInclude(JsonInclude.Include.NON_NULL) ResourcePerformanceCounters.Identity resource) {
		/**
		 * Identifies a counter component without selecting an individual resource.
		 *
		 * @param metric the kind of observation represented by the series
		 * @param fromNodeId the identifier of the sending node
		 * @param toNodeId the identifier of the receiving node
		 * @param countryCode the country group for gateway counts, or {@code null} when not applicable
		 * @param component the counter or latency component, or {@code null} for an unqualified series
		 */
		public Series(Metric metric, String fromNodeId, String toNodeId, String countryCode, Integer component) {
			this(metric, fromNodeId, toNodeId, countryCode, component, null);
		}
		/**
		 * Identifies a traffic counter without a performance component or resource.
		 *
		 * @param metric the kind of observation represented by the series
		 * @param fromNodeId the identifier of the sending node
		 * @param toNodeId the identifier of the receiving node
		 * @param countryCode the country group for gateway counts, or {@code null} when not applicable
		 */
		public Series(Metric metric, String fromNodeId, String toNodeId, String countryCode) {
			this(metric, fromNodeId, toNodeId, countryCode, null);
		}
	}
	/**
	 * Reports one series value within a bucket.
	 *
	 * @param series the identity of the counter being recorded or reported
	 * @param total the count recorded for the series
	 * @param lastObservedAt the timestamp of the latest observation, when available
	 */
	public record Count(Series series, long total, @JsonInclude(JsonInclude.Include.NON_NULL) Long lastObservedAt) {
		/**
		 * Reports a series value without a last-observed timestamp.
		 *
		 * @param series the identity of the counter being recorded or reported
		 * @param total the count recorded for the series
		 */
		public Count(Series series, long total) { this(series, total, null); }
	}
	/**
	 * Reports counts and observed coverage for one UTC interval.
	 *
	 * @param startMs the beginning of the bucket in epoch milliseconds
	 * @param revision the version of the data within this bucket
	 * @param coveredMs the observed coverage in milliseconds
	 * @param partial whether the reading is incomplete
	 * @param counts the observations grouped by series
	 */
	public record Bucket(long startMs, long revision, long coveredMs, boolean partial, List<Count> counts) {}
	/**
	 * Selects a time range of closed buckets. Align both ends to the requested bucket resolution.
	 *
	 * @param fromMs the beginning of the interval in epoch milliseconds
	 * @param toMs the end of the interval in epoch milliseconds
	 */
	public record Range(long fromMs, long toMs) {}
	/**
	 * Contains the closed buckets a node can report for the requested time range.
	 *
	 * @param nodeId the node identifier
	 * @param resolutionSeconds the bucket width in seconds
	 * @param buckets the retained time buckets
	 */
	public record Report(String nodeId, int resolutionSeconds, List<Bucket> buckets) {}
}
