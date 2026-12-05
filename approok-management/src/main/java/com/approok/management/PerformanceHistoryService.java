package com.approok.management;

import static com.approok.core.traffic.PerformanceTrendCounters.BIN_COUNT;
import static com.approok.core.traffic.PerformanceTrendCounters.COVERAGE;
import static com.approok.core.traffic.PerformanceTrendCounters.ERRORS;
import static com.approok.core.traffic.PerformanceTrendCounters.OBSERVATIONS;
import static com.approok.core.traffic.PerformanceTrendCounters.UPPER_BOUNDS_MS;
import static com.approok.core.traffic.ResourcePerformanceCounters.ABORTED;

import java.io.IOException;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

import com.approok.core.app.AppRookApplication;
import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Interprets retained protocol histograms as counts, percentages and approximate percentiles. */
final class PerformanceHistoryService implements AutoCloseable {
	private final TrafficTrendService trends;
	private final PerformanceHistoryConfig policy;
	private final ClusterInspection cluster;
	private final ResourcePerformanceHistory resources;

	PerformanceHistoryService(AppRookApplication app, PerformanceHistoryConfig policy) throws IOException {
		this.policy = policy;
		cluster = new ClusterInspection(app);
		trends = new TrafficTrendService(app, policy);
		try {
			resources = policy.resources() == null || !policy.resources().enabled() ? null : new ResourcePerformanceHistory(app, policy);
		} catch (IOException | RuntimeException failure) {
			trends.close();
			throw failure;
		}
	}

	void start() {
		trends.start();
		if (resources != null) resources.start();
	}

	@Override public void close() {
		try {
			if (resources != null) resources.close();
		} finally { trends.close(); }
	}

	ResourcePerformanceHistory resources() { return resources; }

	Settings settings() {
		var storage = policy.storage();
		return new Settings(policy.httpEnabled(), policy.eventBusEnabled(), storage.pollIntervalMs(), policy.maxPendingBuckets(),
				policy.maxSeries(), storage.allowedLatenessSeconds(), storage.maxDiskBytes(), storage.maxQueryBuckets(),
				TrafficTrendStore.MAX_QUERY_POINTS, storage.tiers(), UPPER_BOUNDS_MS);
	}

	Health health() { return new Health(trends.health(), trends.seriesCount()); }

	Capabilities capabilities() {
		var sources = trends.performanceSources();
		var nodes = new LinkedHashMap<String, Node>();
		cluster.members().forEach(node -> {
			var flags = sources.get(node.id());
			nodes.put(node.id(), new Node(node.id(), node.name(), true,
					flags == null ? null : flags.httpEnabled(), flags == null ? null : flags.eventBusEnabled()));
		});
		for (var protocol : Protocol.values()) for (var id : trends.retainedSources(protocol.metric()))
			nodes.putIfAbsent(id, new Node(id, id, false, null, null));
		return new Capabilities(true, System.currentTimeMillis(), settings(), List.copyOf(nodes.values()));
	}

	Result query(long from, long to, int resolution, String source, Protocol protocol) throws IOException {
		boolean enabled = protocol == Protocol.HTTP ? policy.httpEnabled() : policy.eventBusEnabled();
		var response = trends.query(from, to, resolution, source, protocol.metric());
		var stored = response.history();
		var flags = trends.performanceSources();
		Set<String> expected = new HashSet<>();
		for (var point : stored.buckets()) for (var row : point.sources())
			if (row.counts().stream().anyMatch(count -> count.series().component() == COVERAGE)) expected.add(row.nodeId());
		String sourceState;
		if (!enabled) sourceState = "disabled";
		else if (source == null) {
			long recent = System.currentTimeMillis() - policy.storage().allowedLatenessSeconds() * 1000L;
			if (to >= recent) {
				flags.forEach((id, value) -> { if (value.enabled(protocol)) expected.add(id); });
				response.collection().unobservedNodes().forEach(node -> expected.add(node.nodeId()));
			}
			sourceState = "all";
		} else {
			var status = flags.get(source);
			sourceState = status != null ? status.enabled(protocol) ? "enabled" : "disabled" : expected.isEmpty() ? "unknown" : "historical";
			if (!"disabled".equals(sourceState)) expected.add(source);
		}
		var points = enabled ? stored.buckets().stream().map(point -> summarize(point, expected.size(), stored.impacts())).toList() : List.<Point>of();
		return new Result(enabled, protocol, source, sourceState, response.collection().state(), stored.impactTrackingLimited(), points);
	}

	static Point summarize(TrafficTrendStore.Point point, int expectedSources, List<TrafficTrendStore.Impact> impacts) {
		return summarize(point, expectedSources, impacts, false);
	}

	static Point summarize(TrafficTrendStore.Point point, int expectedSources, List<TrafficTrendStore.Impact> impacts, boolean resource) {
		long covered = 0, operations = 0, errors = 0, latency = 0, aborted = 0;
		Long last = null;
		var histogram = new long[BIN_COUNT];
		var observed = new HashSet<String>();
		for (var row : point.sources()) for (var count : row.counts()) {
			int component = count.series().component();
			switch (component) {
				case COVERAGE -> { covered += count.total(); observed.add(row.nodeId()); }
				case OBSERVATIONS -> {
					operations += count.total();
					if (count.lastObservedAt() != null && (last == null || count.lastObservedAt() > last)) last = count.lastObservedAt();
				}
				case ERRORS -> errors += count.total();
				case ABORTED -> aborted += count.total();
				default -> { histogram[component] += count.total(); latency += count.total(); }
			}
		}
		long expected = (point.endMs() - point.startMs()) * expectedSources;
		boolean impacted = impacts.stream().anyMatch(impact -> impact.fromMs() < point.endMs() && impact.toMs() > point.startMs());
		boolean resourcePartial = resource && (covered > expected || point.sources().stream().anyMatch(TrafficTrendStore.Row::partial));
		String coverage = covered == 0 ? "missing" : impacted || resourcePartial || covered < expected ? "partial" : "complete";
		Integer p95 = null;
		boolean overflow = false;
		if (latency > 0) {
			long rank = latency - latency / 20;
			int index = 0;
			while (rank > histogram[index]) rank -= histogram[index++];
			overflow = index == BIN_COUNT - 1;
			p95 = UPPER_BOUNDS_MS.get(Math.min(index, UPPER_BOUNDS_MS.size() - 1));
		}
		return new Point(point.startMs(), point.endMs(), coverage, point.finalized(), operations, errors,
				operations == 0 ? null : 100.0 * errors / operations, latency, p95, overflow, last,
				covered, expected, observed.size(), Arrays.stream(histogram).boxed().toList(), resource ? aborted : null);
	}

	/**
	 * Reports which protocols are collected and the limits and resolutions clients can query.
	 */
	record Settings(boolean httpEnabled, boolean eventBusEnabled, int pollIntervalMs, int maxPendingBuckets, int maxSeries,
			int allowedLatenessSeconds, long maxDiskBytes, int maxQueryBuckets, int maxQueryPoints,
			List<TrendConfig.Tier> tiers, List<Integer> latencyUpperBoundsMs) {}
	/**
	 * Lists protocol performance settings and the available node sources.
	 */
	record Capabilities(boolean enabled, long observedAt, Settings settings, List<Node> nodes) {}
	/**
	 * Identifies a node and the protocols it reports.
	 */
	record Node(String nodeId, String name, boolean active, Boolean httpEnabled, Boolean eventBusEnabled) {}
	/**
	 * Summarizes collection health and the number of stored performance series.
	 */
	record Health(TrafficTrendService.Health history, int series) {}
	/**
	 * Returns protocol history buckets and describes the selected source's collection state.
	 */
	record Result(boolean enabled, Protocol protocol, String sourceNodeId, String sourceState, String collectionState,
			boolean impactTrackingLimited, List<Point> buckets) {}
	/**
	 * Reports operation counts, timing, and coverage for one performance bucket.
	 */
	record Point(long fromMs, long toMs, String coverage, boolean finalized, long observations, long errors,
			Double errorRatePercent, long latencySamples, Integer p95Ms, boolean p95Overflow, Long lastObservedAt,
			long observedSourceMs, long expectedSourceMs, int observedSources, List<Long> latencyHistogram,
			@JsonInclude(JsonInclude.Include.NON_NULL) Long aborted) {}
}
