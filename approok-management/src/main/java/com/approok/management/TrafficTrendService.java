package com.approok.management;

import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.traffic.TrafficDiagnostics;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.TrafficTrendCounters;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Range;
import com.approok.core.traffic.TrafficTrendCounters.Report;
import com.approok.core.traffic.TrafficTrendCounters.Series;

/** Pulls bounded closed intervals independently from the live snapshot and event cache. */
final class TrafficTrendService implements AutoCloseable {
	private final AppRookApplication app;
	private final TrendConfig config;
	private final ClusterInspection cluster;
	private final TrafficTrendStore store;
	private final PerformanceHistoryConfig performance;
	private volatile Map<String, PerformanceTrendCounters.Settings> performanceSources = Map.of();
	private final AtomicBoolean polling = new AtomicBoolean();
	private volatile PollStatus status = new PollStatus("warming_up", 0, List.of());
	private volatile Long lastSuccessfulAt;
	private volatile boolean closed;
	private long timer = -1;

	TrafficTrendService(AppRookApplication app, TrendConfig config) throws IOException {
		this(app, config, null);
	}

	TrafficTrendService(AppRookApplication app, PerformanceHistoryConfig config) throws IOException {
		this(app, config.storage(), config);
	}

	private TrafficTrendService(AppRookApplication app, TrendConfig config, PerformanceHistoryConfig performance) throws IOException {
		this.app = app;
		this.config = config;
		this.performance = performance;
		cluster = new ClusterInspection(app);
		var clusterConfig = app.getClusterConfig();
		String name = clusterConfig == null ? app.name() : clusterConfig.getClusterName();
		store = performance == null ? new TrafficTrendStore(config, name)
				: new TrafficTrendStore(config, name + "/performance-histogram-v1", performance.maxSeries());
	}

	synchronized void start() {
		if (!closed) timer = app.periodic(ignored -> poll(), config.pollIntervalMs(), config.pollIntervalMs());
	}

	private void poll() {
		if (closed || !polling.compareAndSet(false, true)) return;
		try {
			long now = System.currentTimeMillis();
			long width = config.tiers().getFirst().widthMs();
			var range = new Range(bucketStart(now - config.allowedLatenessSeconds() * 1000L, width), bucketStart(now, width));
			if (range.fromMs() >= range.toMs()) {
				polling.set(false);
				return;
			}
			var body = new JsonObject().put("fromMs", range.fromMs()).put("toMs", range.toMs());
			ClusterInspection.gather(cluster.members().stream().map(node -> cluster.request(node,
					performance == null ? TrafficTrendCounters.topic(node.id()) : PerformanceTrendCounters.topic(node.id()),
					body, payload -> decode(node.id(), payload, range, width))
					.handle((result, error) -> error == null ? result : new Observation(node.id(), null, null,
							TrafficDiagnostics.REPORT_TOO_LARGE.equals(error.getMessage()) ? "too_large" : ClusterInspection.failureStatus(error))))
					.toList()).whenComplete((observations, failure) -> {
				if (closed) { polling.set(false); return; }
				try { app.runOnWorker(ignored -> persist(observations, failure)); }
				catch (RuntimeException rejected) { failPoll(); }
			});
		} catch (RuntimeException failure) { failPoll(); }
	}

	private void persist(List<Observation> observations, Throwable failure) {
		if (closed) { polling.set(false); return; }
		long now = System.currentTimeMillis();
		if (failure != null) { failPoll(); return; }
		var unobserved = observations.stream().filter(item -> item.error() != null)
				.map(item -> new Unobserved(item.nodeId(), item.error())).toList();
		if (performance != null) {
			var sources = new java.util.HashMap<String, PerformanceTrendCounters.Settings>();
			observations.forEach(item -> { if (item.settings() != null) sources.put(item.nodeId(), item.settings()); });
			performanceSources = Map.copyOf(sources);
		}
		try {
			store.maintain(now);
			var reports = observations.stream().map(Observation::report).filter(java.util.Objects::nonNull).toList();
			boolean limited = store.ingest(reports, now);
			if (!limited && reports.stream().anyMatch(report -> !report.buckets().isEmpty())) lastSuccessfulAt = now;
			status = new PollStatus(limited ? "budget_rejected" : unobserved.isEmpty() ? "ok" : "partial",
					now, unobserved);
		} catch (IOException | RuntimeException error) {
			if (!"disk_error".equals(status.state())) app.logger().warn("Traffic trend store write failed");
			status = new PollStatus("disk_error", now, unobserved);
		} finally { polling.set(false); }
	}

	private void failPoll() {
		status = new PollStatus("poll_error", System.currentTimeMillis(), List.of());
		polling.set(false);
	}

	private Observation decode(String nodeId, Buffer payload, Range range, long width) {
		if (payload != null && payload.length() > TrafficDiagnostics.MAX_REPORT_BYTES) {
			throw new IllegalArgumentException(TrafficDiagnostics.REPORT_TOO_LARGE);
		}
		PerformanceTrendCounters.Settings flags = null;
		Report report;
		if (performance == null) {
			report = Json.decodeValue(payload, Report.class);
		} else {
			var result = Json.decodeValue(payload, PerformanceTrendCounters.Report.class);
			if (result == null || result.settings() == null) throw new IllegalArgumentException("Invalid performance report");
			flags = result.settings();
			report = result.history();
			if (report == null && !flags.httpEnabled() && !flags.eventBusEnabled()) return new Observation(nodeId, null, flags, null);
		}
		if (report == null || !nodeId.equals(report.nodeId()) || report.resolutionSeconds() * 1000L != width || report.buckets() == null) {
			throw new IllegalArgumentException("Invalid traffic trend report");
		}
		var starts = new HashSet<Long>();
		for (var bucket : report.buckets()) {
			if (bucket == null || bucket.startMs() % width != 0 || bucket.startMs() < range.fromMs() || bucket.startMs() >= range.toMs()
					|| !starts.add(bucket.startMs()) || bucket.revision() < 0 || bucket.coveredMs() < 1 || bucket.coveredMs() > width
					|| bucket.counts() == null || bucket.counts().size() > 1024) invalid();
			if (flags != null) validatePerformanceBucket(bucket, flags, width);
			else {
				var seen = new HashSet<Series>();
				for (var count : bucket.counts()) {
					if (count == null || count.total() <= 0 || count.lastObservedAt() != null || !validSeries(count.series(), nodeId) || !seen.add(count.series())) invalid();
				}
			}
		}
		if (flags != null) report = new Report(report.nodeId(), report.resolutionSeconds(), report.buckets().stream().map(bucket ->
				new TrafficTrendCounters.Bucket(bucket.startMs(), bucket.revision(), bucket.coveredMs(), bucket.partial(),
						bucket.counts().stream().filter(count -> count.series().metric() == Metric.HTTP_PERFORMANCE
								? performance.httpEnabled() : performance.eventBusEnabled()).toList()))
				.filter(bucket -> !bucket.counts().isEmpty()).toList());
		return new Observation(nodeId, report, flags, null);
	}

	private static void validatePerformanceBucket(TrafficTrendCounters.Bucket bucket, PerformanceTrendCounters.Settings flags, long width) {
		var values = new long[2][PerformanceTrendCounters.BIN_COUNT + 3];
		for (var count : bucket.counts()) {
			if (count == null || count.series() == null || count.total() <= 0 || count.total() > Math.max(width, 1_000_000_000_000L)) invalid();
			var series = count.series();
			Integer component = series.component();
			if (series.fromNodeId() != null || series.toNodeId() != null || series.countryCode() != null || series.resource() != null || component == null
					|| component < PerformanceTrendCounters.COVERAGE || component >= PerformanceTrendCounters.BIN_COUNT) invalid();
			var protocol = series.metric() == Metric.HTTP_PERFORMANCE ? Protocol.HTTP : series.metric() == Metric.EVENTBUS_PERFORMANCE ? Protocol.EVENTBUS : null;
			if (protocol == null || !flags.enabled(protocol)) invalid();
			var parts = values[protocol.ordinal()];
			int slot = component + 3;
			if (parts[slot] != 0) invalid();
			parts[slot] = count.total();
			Long last = count.lastObservedAt();
			if (component == PerformanceTrendCounters.OBSERVATIONS
					? last == null || last < bucket.startMs() || last >= bucket.startMs() + width : last != null) invalid();
		}
		for (var protocol : Protocol.values()) {
			var parts = values[protocol.ordinal()];
			long elapsed = 0;
			for (int i = 3; i < parts.length; i++) elapsed += parts[i];
			if (parts[0] != (flags.enabled(protocol) ? bucket.coveredMs() : 0) || parts[2] > parts[1] || elapsed > parts[1]) invalid();
		}
	}

	private static boolean validSeries(Series series, String nodeId) {
		if (series == null || series.metric() == null || series.component() != null || series.resource() != null
				|| series.metric() == Metric.HTTP_PERFORMANCE || series.metric() == Metric.EVENTBUS_PERFORMANCE) return false;
		if (series.metric() == TrafficTrendCounters.Metric.GATEWAY_REQUESTS) {
			return series.fromNodeId() == null && series.toNodeId() == null && series.countryCode() != null
					&& series.countryCode().matches("[A-Z]{2}|PRIVATE|UNKNOWN");
		}
		return series.countryCode() == null && validId(series.fromNodeId()) && validId(series.toNodeId())
				&& !series.fromNodeId().equals(series.toNodeId()) && nodeId.equals(
						series.metric() == TrafficTrendCounters.Metric.EVENTBUS ? series.toNodeId() : series.fromNodeId());
	}

	private static boolean validId(String value) { return value != null && value.matches("[a-zA-Z0-9_-]{1,128}"); }
	private static void invalid() { throw new IllegalArgumentException("Invalid traffic trend bucket"); }

	Response query(long from, long to, int resolution, String source, Metric metric) throws IOException {
		if (source != null && !validId(source)) throw new IllegalArgumentException("Invalid sourceNodeId");
		return new Response(status, store.query(from, to, resolution, source, metric, System.currentTimeMillis()));
	}

	TrendConfig config() { return config; }
	Health health() { return new Health(status, lastSuccessfulAt, store.health()); }
	Map<String, PerformanceTrendCounters.Settings> performanceSources() { return performanceSources; }
	java.util.Set<String> retainedSources(Metric metric) { return store.retainedSources(metric); }
	int seriesCount() { return store.seriesCount(); }

	@Override public synchronized void close() {
		if (closed) return;
		closed = true;
		if (timer >= 0) app.cancel(timer);
		try { store.close(); } catch (IOException failure) { app.logger().warn("Could not close traffic trend store"); }
	}

	/**
	 * Holds one node's trend buckets, performance settings, or collection error.
	 */
	private record Observation(String nodeId, Report report, PerformanceTrendCounters.Settings settings, String error) {}
	/**
	 * Explains why an expected node is missing from a polling pass.
	 */
	record Unobserved(String nodeId, String status) {}
	/**
	 * Records when collection ran and which nodes it could not observe.
	 */
	record PollStatus(String state, long checkedAt, List<Unobserved> unobservedNodes) {}
	/**
	 * Combines a traffic history query with the current collection status.
	 */
	record Response(PollStatus collection, TrafficTrendStore.Query history) {}
	/**
	 * Reports traffic history collection progress and storage health.
	 */
	record Health(PollStatus collection, Long lastSuccessfulAt, TrafficTrendStore.Health storage) {}
}
