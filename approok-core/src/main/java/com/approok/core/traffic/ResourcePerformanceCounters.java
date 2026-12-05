package com.approok.core.traffic;

import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongSupplier;

import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.PerformanceTrendCounters.Settings;
import com.approok.core.traffic.TrafficTrendCounters.Range;

/** Bounded per-listener and per-topic counters with separate locks for admitted resources. */
public final class ResourcePerformanceCounters {
	/**
	 * Component that counts operations that ended before completion.
	 */
	public static final int ABORTED = -4;
	/**
	 * Maximum number of buckets one resource history request can select.
	 */
	public static final int MAX_REPORT_BUCKETS = 32;
	/**
	 * Maximum number of UTF-16 code units accepted for a tracked topic.
	 */
	public static final int MAX_TOPIC_LENGTH = 512;
	/**
	 * Observation ceiling for a single resource bucket.
	 */
	public static final long MAX_OPERATIONS_PER_BUCKET = 1_000_000_000_000L;
	private static final String TOPIC_SUFFIX = "-resource-performance";
	private static final long[] EMPTY_HISTOGRAM = new long[0];

	private final Map<Key, Source> sources = new LinkedHashMap<>();
	private final Settings settings;
	private final int limit;
	private final int retained;
	private final long width;
	private final LongSupplier clock;
	private boolean truncated;

	ResourcePerformanceCounters(PerformanceHistoryConfig config, Settings settings, LongSupplier clock) {
		this.settings = settings;
		limit = config.resources().maxResourcesPerNode();
		retained = config.maxPendingBuckets();
		width = config.storage().tiers().getFirst().widthMs();
		this.clock = clock;
	}

	/**
	 * Builds the cluster topic for a node's individual resource performance history.
	 *
	 * @param nodeId the node identifier
	 * @return the node's resource performance topic
	 */
	public static String topic(String nodeId) { return nodeId + TOPIC_SUFFIX; }

	/**
	 * Checks whether a topic addresses resource performance history for this node.
	 *
	 * @param topic the event bus topic
	 * @param nodeId the node identifier
	 * @return whether the topic matches
	 */
	public static boolean isTopic(String topic, String nodeId) {
		return topic != null && topic.length() == nodeId.length() + TOPIC_SUFFIX.length()
				&& topic.startsWith(nodeId) && topic.endsWith(TOPIC_SUFFIX);
	}

	/**
	 * Checks whether a topic identifier can be tracked.
	 *
	 * @param topic the event bus topic
	 * @return whether the topic is nonempty, within the length limit, and valid UTF-8 input
	 */
	public static boolean validTopic(String topic) {
		return topic != null && !topic.isEmpty() && topic.length() <= MAX_TOPIC_LENGTH && StandardCharsets.UTF_8.newEncoder().canEncode(topic);
	}

	/**
	 * Builds a stable identifier for an event bus topic without carrying the topic text in the key.
	 *
	 * @param topic the event bus topic
	 * @return the derived history key
	 */
	public static String topicKey(String topic) { return HistoryIdentity.hash("eventbus-topic", topic); }

	/**
	 * Starts collecting performance for an HTTP listener if enabled and there is room. Close the
	 * returned registration when the listener stops.
	 *
	 * @param listenerId the identifier of the HTTP listener
	 * @param historyKey the stable key used to associate readings across listener restarts
	 * @return the registration, or {@code null} if the resource is not tracked
	 */
	public Registration registerHttp(String listenerId, String historyKey) {
		return settings.httpEnabled() ? register(new Key(Protocol.HTTP, listenerId), historyKey) : null;
	}

	/**
	 * Starts collecting performance for an event bus topic if enabled and there is room. Close the
	 * returned registration when the consumer is unregistered.
	 *
	 * @param topic the event bus topic
	 * @return the registration, or {@code null} if the topic is not tracked
	 */
	public Registration registerConsumer(String topic) {
		if (!settings.eventBusEnabled()) return null;
		if (validTopic(topic)) return register(new Key(Protocol.EVENTBUS, topicKey(topic)), null);
		synchronized (this) { truncated = true; }
		return null;
	}

	private synchronized Registration register(Key key, String historyKey) {
		var source = sources.get(key);
		if (source == null) {
			if (sources.size() >= limit) {
				long earliest = earliest(bucketStart(clock.getAsLong(), width));
				sources.values().removeIf(candidate -> candidate.expired(earliest));
				if (sources.size() >= limit) {
					truncated = true;
					return null;
				}
			}
			source = new Source(key, historyKey);
			sources.put(key, source);
		}
		source.open();
		return new Registration(source);
	}

	/**
	 * Captures only closed, aligned buckets. Consumers can page by time.
	 *
	 * @param nodeId the node identifier
	 * @param range the time range to report
	 * @return closed performance buckets for the selected range
	 */
	public Report report(String nodeId, Range range) {
		if (range == null || range.fromMs() < 0 || range.toMs() <= range.fromMs()
				|| range.fromMs() % width != 0 || range.toMs() % width != 0
				|| (range.toMs() - range.fromMs()) / width > MAX_REPORT_BUCKETS) {
			throw new IllegalArgumentException("Invalid resource performance range");
		}
		List<Source> selected;
		boolean limited;
		synchronized (this) {
			selected = List.copyOf(sources.values());
			limited = truncated;
		}
		long current = bucketStart(clock.getAsLong(), width);
		long from = Math.max(range.fromMs(), earliest(current));
		long to = Math.min(range.toMs(), current);
		return new Report(nodeId, (int) (width / 1000), settings, limited,
				selected.stream().map(source -> source.report(from, to, current)).toList());
	}

	private long earliest(long bucket) { return bucket - (retained - 1L) * width; }

	/**
	 * Holds the counters for one active resource registration. Close the handle when the listener or
	 * consumer stops so the collector can retire the resource once its history expires.
	 */
	public final class Registration implements AutoCloseable {
		private final Source source;
		private boolean closed;

		private Registration(Source source) { this.source = source; }

		/**
		 * Records a completed operation for this resource.
		 *
		 * @param durationNanos the duration in nanoseconds, or a negative value if unmeasured
		 * @param failed whether the operation failed
		 */
		public void record(boolean failed, long durationNanos) { source.record(failed, durationNanos, false); }
		/**
		 * Records an operation that ended before normal completion.
		 */
		public void abort() { source.record(false, -1, true); }

		@Override public synchronized void close() {
			if (closed) return;
			closed = true;
			source.close();
		}
	}

	/**
	 * Identifies a registered listener or consumer counter by protocol and ID.
	 */
	private record Key(Protocol protocol, String id) {}

	/**
	 * Tracks retained buckets and active registrations for one resource.
	 */
	private final class Source {
		private final Key key;
		private final String historyKey;
		private final TreeMap<Long, Tally> tallies = new TreeMap<>();
		private int registrations;
		private long activeFrom;
		private long lastActivity;
		private long activeStart;
		private Tally activeTally;

		Source(Key key, String historyKey) {
			this.key = key;
			this.historyKey = historyKey;
		}

		synchronized void open() {
			long now = time();
			if (registrations++ == 0) activeFrom = now;
		}

		synchronized void close() {
			long now = time();
			if (--registrations != 0) return;
			long current = bucketStart(now, width);
			long earliest = trim(current);
			for (long start = Math.max(earliest, bucketStart(activeFrom, width)); start <= current; start += width) {
				long covered = intersection(start, activeFrom, now);
				if (covered > 0) {
					var tally = tallies.computeIfAbsent(start, ignored -> new Tally());
					tally.covered = Math.min(width, tally.covered + covered);
					tally.revision++;
				}
			}
		}

		synchronized void record(boolean failed, long nanos, boolean abort) {
			long now = time();
			var tally = tallyAt(now);
			if (abort ? tally.aborted >= MAX_OPERATIONS_PER_BUCKET : tally.observations >= MAX_OPERATIONS_PER_BUCKET) {
				if (!tally.limited) { tally.limited = true; tally.revision++; }
				return;
			}
			tally.revision++;
			if (abort) {
				tally.aborted++;
			} else {
				tally.observations++;
				if (failed) tally.errors++;
				if (nanos >= 0) tally.histogram[PerformanceTrendCounters.bin(nanos)]++;
				tally.lastObservedAt = now;
			}
		}

		private Tally tallyAt(long now) {
			if (activeTally != null && now >= activeStart && now - activeStart < width) return activeTally;
			long start = bucketStart(now, width);
			trim(start);
			activeStart = start;
			activeTally = tallies.computeIfAbsent(start, ignored -> new Tally());
			return activeTally;
		}

		synchronized boolean expired(long earliest) {
			return registrations == 0 && lastActivity < earliest;
		}

		synchronized Resource report(long from, long to, long current) {
			trim(current);
			var samples = new ArrayList<Sample>();
			for (long start = from; start < to; start += width) {
				var tally = tallies.get(start);
				long covered = tally == null ? 0 : tally.covered;
				if (registrations != 0) covered += intersection(start, activeFrom, to);
				if (covered == 0 && (tally == null || tally.observations + tally.aborted == 0)) continue;
				long observedMs = Math.clamp(covered, 1, width);
				boolean partial = covered < width || tally != null && tally.limited;
				samples.add(tally == null ? new Sample(start, 0, observedMs, partial, 0, 0, 0, null, EMPTY_HISTOGRAM)
						: new Sample(start, tally.revision, observedMs, partial, tally.observations, tally.errors,
								tally.aborted, tally.observations == 0 ? null : tally.lastObservedAt,
								tally.observations == 0 ? EMPTY_HISTOGRAM : tally.histogram.clone()));
			}
			return new Resource(key.protocol(), key.id(), historyKey, registrations != 0, samples);
		}

		private long time() {
			lastActivity = Math.max(lastActivity, clock.getAsLong());
			return lastActivity;
		}

		private long trim(long start) {
			long earliest = earliest(start);
			tallies.headMap(earliest, false).clear();
			if (activeStart < earliest) activeTally = null;
			return earliest;
		}
	}

	private long intersection(long bucket, long from, long to) {
		return Math.max(0, Math.min(to, bucket + width) - Math.max(bucket, from));
	}

	/**
	 * Accumulates operation counts, coverage, and latency bins for one resource interval.
	 */
	private static final class Tally {
		private long revision;
		private long covered;
		private long observations;
		private long errors;
		private long aborted;
		private long lastObservedAt;
		private boolean limited;
		private final long[] histogram = new long[PerformanceTrendCounters.BIN_COUNT];
	}

	/**
	 * Contains closed performance buckets for the resources selected on one node.
	 *
	 * @param nodeId the node identifier
	 * @param resolutionSeconds the bucket width in seconds
	 * @param settings the settings used to produce this report
	 * @param truncated whether capacity limits excluded data
	 * @param resources the resources with retained performance data
	 */
	public record Report(String nodeId, Integer resolutionSeconds, Settings settings, boolean truncated, List<Resource> resources) {}
	/**
	 * Identifies a resource and its series across reports from the same node.
	 *
	 * @param sourceNodeId the identifier of the source node
	 * @param nodeHistoryKey the stable history identifier for the source node
	 * @param resourceId the identifier of the tracked resource
	 * @param historyKey the stable identifier used to join this resource's history
	 */
	public record Identity(String sourceNodeId, String nodeHistoryKey, String resourceId, String historyKey) {}
	/**
	 * Groups performance buckets under a listener or event bus topic identifier.
	 *
	 * @param protocol the network protocol or traffic category
	 * @param id the identifier of the resource
	 * @param historyKey the stable identifier used to join this resource's history
	 * @param active whether the resource still has an active registration
	 * @param buckets the retained time buckets
	 */
	public record Resource(Protocol protocol, String id, String historyKey, boolean active, List<Sample> buckets) {}
	/**
	 * Reports the measured activity and coverage for one resource bucket.
	 *
	 * @param startMs the beginning of the bucket in epoch milliseconds
	 * @param revision the version of the data within this bucket
	 * @param coveredMs the observed coverage in milliseconds
	 * @param partial whether the reading is incomplete
	 * @param observations the number of observations in the bucket
	 * @param errors the number of recorded errors
	 * @param aborted the number of operations that ended before completion
	 * @param lastObservedAt the timestamp of the latest observation, when available
	 * @param histogram the observation counts grouped into latency bins
	 */
	public record Sample(long startMs, long revision, long coveredMs, boolean partial, long observations,
			long errors, long aborted, Long lastObservedAt, long[] histogram) {}
}
