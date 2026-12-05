package com.approok.core.traffic;

import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;
import java.util.function.LongSupplier;

import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.traffic.TrafficTrendCounters.Bucket;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Range;
import com.approok.core.traffic.TrafficTrendCounters.Series;

/** Fixed bins per protocol and closed UTC bucket. Data volume is independent of request labels and traffic rate. */
public final class PerformanceTrendCounters {
	/**
	 * Component that records the time covered by the collector.
	 */
	public static final int COVERAGE = -3;
	/**
	 * Component that counts observed operations.
	 */
	public static final int OBSERVATIONS = -2;
	/**
	 * Component that counts failed operations.
	 */
	public static final int ERRORS = -1;
	/**
	 * Inclusive latency bucket limits in milliseconds. The last bin holds larger values.
	 */
	public static final List<Integer> UPPER_BOUNDS_MS = List.of(1, 2, 4, 8, 16, 32, 64, 128, 256, 512, 1000,
			2000, 4000, 8000, 16000, 32000, 64000);
	/**
	 * The number of latency bins, including the overflow bin.
	 */
	public static final int BIN_COUNT = UPPER_BOUNDS_MS.size() + 1;
	private static final Protocol[] PROTOCOLS = Protocol.values();

	private final PerformanceHistoryConfig config;
	private final Settings settings;
	private final LongSupplier clock;
	private final long startedAt;
	private final long width;
	private final ResourcePerformanceCounters resources;
	private final TreeMap<Long, Interval> pending = new TreeMap<>();
	private long activeStart;
	private Interval activeInterval;

	/**
	 * Starts collecting performance for the enabled protocols at the configured storage resolution.
	 *
	 * @param config the configuration to apply
	 * @param settings the settings used to produce this report
	 */
	public PerformanceTrendCounters(PerformanceHistoryConfig config, Settings settings) {
		this(config, settings, System::currentTimeMillis);
	}

	/**
	 * Starts collecting performance for the enabled protocols at the configured storage resolution.
	 */
	PerformanceTrendCounters(PerformanceHistoryConfig config, Settings settings, LongSupplier clock) {
		this.config = config;
		this.settings = settings;
		this.clock = clock;
		startedAt = clock.getAsLong();
		width = config.storage().tiers().getFirst().widthMs();
		var details = config.resources();
		var selection = details == null ? new Settings(false, false)
				: new Settings(settings.httpEnabled() && details.httpEnabled(), settings.eventBusEnabled() && details.eventBusEnabled());
		resources = selection.httpEnabled() || selection.eventBusEnabled() ? new ResourcePerformanceCounters(config, selection, clock) : null;
	}

	/**
	 * Builds the cluster topic used to poll a node's performance history.
	 *
	 * @param nodeId the node identifier
	 * @return the node's performance history topic
	 */
	public static String topic(String nodeId) { return nodeId + "-performance-history"; }
	/**
	 * {@return the enabled protocols for this collector}
	 */
	public Settings settings() { return settings; }
	/**
	 * {@return the per-resource counters, or {@code null} when resource history is disabled}
	 */
	public ResourcePerformanceCounters resources() { return resources; }

	/**
	 * Records an operation for an enabled protocol. A negative duration contributes to counts without
	 * recording a latency bin.
	 *
	 * @param durationNanos the operation duration in nanoseconds, or a negative value when unmeasured
	 * @param protocol the network protocol or traffic category
	 * @param failed whether the operation failed
	 */
	public synchronized void record(Protocol protocol, boolean failed, long durationNanos) {
		if (!settings.enabled(protocol)) return;
		long now = clock.getAsLong();
		if (now < startedAt) return;
		var interval = intervalAt(now);
		var tally = interval.protocols[protocol.ordinal()];
		if (tally.observations == Long.MAX_VALUE || interval.revision == Long.MAX_VALUE) return;
		interval.revision++;
		tally.observations++;
		if (failed) tally.errors++;
		tally.lastObserved = Math.max(tally.lastObserved, now);
		if (durationNanos >= 0) tally.bins[bin(durationNanos)]++;
	}

	private Interval intervalAt(long now) {
		if (activeInterval != null && now >= activeStart && now - activeStart < width) return activeInterval;
		long start = bucketStart(now, width);
		trim(start);
		activeStart = start;
		activeInterval = pending.computeIfAbsent(start, ignored -> new Interval());
		return activeInterval;
	}

	static int bin(long nanos) {
		for (int i = 0; i < UPPER_BOUNDS_MS.size(); i++) if (nanos <= UPPER_BOUNDS_MS.get(i) * 1_000_000L) return i;
		return BIN_COUNT - 1;
	}

	/**
	 * Returns performance counts and latency bins for closed, retained buckets in the requested
	 * range.
	 *
	 * @param nodeId the node identifier
	 * @param range the time range to report
	 * @return the collection settings and retained buckets
	 */
	public synchronized Report report(String nodeId, Range range) {
		if (range == null || range.fromMs() < 0 || range.toMs() <= range.fromMs() || range.fromMs() % width != 0
				|| range.toMs() % width != 0 || (range.toMs() - range.fromMs()) / width > 121)
			throw new IllegalArgumentException("Invalid performance history range");
		long current = bucketStart(clock.getAsLong(), width);
		long from = Math.max(range.fromMs(), Math.max(trim(current), bucketStart(startedAt, width)));
		var buckets = new ArrayList<Bucket>();
		if (settings.httpEnabled() || settings.eventBusEnabled()) {
			for (long start = from; start < Math.min(current, range.toMs()); start += width) {
				var interval = pending.get(start);
				long covered = start + width - Math.max(start, startedAt);
				var counts = new ArrayList<Count>();
				for (var protocol : PROTOCOLS) {
					if (!settings.enabled(protocol)) continue;
					add(counts, protocol, COVERAGE, covered, null);
					if (interval == null) continue;
					var tally = interval.protocols[protocol.ordinal()];
					add(counts, protocol, OBSERVATIONS, tally.observations, tally.lastObserved);
					add(counts, protocol, ERRORS, tally.errors, null);
					for (int bin = 0; bin < BIN_COUNT; bin++) add(counts, protocol, bin, tally.bins[bin], null);
				}
				buckets.add(new Bucket(start, interval == null ? 0 : interval.revision, covered, covered < width, counts));
			}
		}
		return new Report(settings, new TrafficTrendCounters.Report(nodeId, (int) (width / 1000), buckets));
	}

	private long trim(long current) {
		long earliest = current - (config.maxPendingBuckets() - 1L) * width;
		pending.headMap(earliest, false).clear();
		if (activeStart < earliest) activeInterval = null;
		return earliest;
	}

	private static void add(List<Count> counts, Protocol protocol, int component, long total, Long last) {
		if (total > 0) counts.add(new Count(new Series(protocol.metric(), null, null, null, component), total, last));
	}

	/**
	 * Holds the protocol totals and revision for one interval.
	 */
	private static final class Interval {
		private final Tally[] protocols = { new Tally(), new Tally() };
		private long revision;
	}

	/**
	 * Accumulates operation counts and latency bins for one protocol.
	 */
	private static final class Tally {
		private final long[] bins = new long[BIN_COUNT];
		private long observations;
		private long errors;
		private long lastObserved;
	}

	/**
	 * Selects the protocol whose operations a performance counter reports.
	 */
	public enum Protocol {
		/**
		 * HTTP request performance.
		 */
		HTTP(Metric.HTTP_PERFORMANCE),
		/**
		 * Event bus delivery performance.
		 */
		EVENTBUS(Metric.EVENTBUS_PERFORMANCE);
		private final Metric metric;
		Protocol(Metric metric) { this.metric = metric; }
		/**
		 * {@return the history metric for this protocol}
		 */
		public Metric metric() { return metric; }
	}

	/**
	 * Selects which protocol counters can receive observations.
	 *
	 * @param httpEnabled whether HTTP measurements are enabled
	 * @param eventBusEnabled whether event bus measurements are enabled
	 */
	public record Settings(boolean httpEnabled, boolean eventBusEnabled) {
		/**
		 * Checks whether this configuration collects the protocol.
		 *
		 * @param protocol the protocol to check
		 * @return whether collection is enabled
		 */
		public boolean enabled(Protocol protocol) { return protocol == Protocol.HTTP ? httpEnabled : eventBusEnabled; }
	}
	/**
	 * Combines the performance collection settings with the reported time buckets.
	 *
	 * @param settings the settings used to produce this report
	 * @param history the settings for the history collector
	 */
	public record Report(Settings settings, TrafficTrendCounters.Report history) {}
}
