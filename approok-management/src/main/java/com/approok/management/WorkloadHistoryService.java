package com.approok.management;

import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.TrafficTrendCounters.Bucket;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Report;
import com.approok.core.traffic.TrafficTrendCounters.Series;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Persists sampled rates from the same node-local diagnostics used by the workload inventory. */
final class WorkloadHistoryService implements AutoCloseable {
	private static final int POLL_MS = 5_000;
	private static final int FINE_SECONDS = 15;
	private static final long FINE_MS = FINE_SECONDS * 1000L;
	private static final int NODES_PER_POLL = 32;
	private static final int ITEMS_PER_KIND = 128;
	private static final int MAX_KEY_LENGTH = 4096;
	private static final int RATE_SCALE = 1000;
	private static final int SUM = 0, SAMPLES = 1, PARTIAL = 2;

	private final AppRookApplication app;
	private final ClusterInspection cluster;
	private final TrendConfig config;
	private final TrafficTrendStore store;
	private final TcpListenerWorkloadHistory tcpDetails;
	private final Map<String, String> legacySources;
	private final AtomicBoolean polling = new AtomicBoolean();
	private final Map<String, Accumulator> pending = new HashMap<>();
	private final Map<String, Map<String, Listener>> tcpBaselines = new HashMap<>();
	private long pendingAt = -1;
	private long timer = -1;
	private int offset;
	private volatile boolean closed;
	private volatile String state = "waiting";

	WorkloadHistoryService(AppRookApplication app, ResourceHistoryConfig resources) throws IOException {
		this.app = app;
		cluster = new ClusterInspection(app);
		long disk = resources.maxDiskBytes();
		var directory = Path.of(resources.directory()).resolve("workload-history");
		config = new TrendConfig(true, directory.toString(), disk, 60, POLL_MS, resources.maxQueryBuckets(),
				List.of(new TrendConfig.Tier(FINE_SECONDS, 5400, disk / 3),
						new TrendConfig.Tier(60, 21600, disk / 5), new TrendConfig.Tier(300, 86400, disk / 5)));
		var clusterConfig = app.getClusterConfig();
		String name = clusterConfig == null ? app.name() : clusterConfig.getClusterName();
		legacySources = legacySources(directory.resolve("legacy-sources.json"));
		store = new TrafficTrendStore(config, name + "/node-workload-rates-v1");
		try {
			var options = resources.tcpListenerDetails();
			tcpDetails = options == null || !options.enabled() ? null
					: new TcpListenerWorkloadHistory(app, resources, config, name, ITEMS_PER_KIND);
		} catch (IOException | RuntimeException failure) {
			try { store.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
			throw failure;
		}
	}

	synchronized void start() {
		if (!closed && timer < 0) timer = app.periodic(ignored -> poll(), 100, POLL_MS);
	}

	private void poll() {
		if (closed || !polling.compareAndSet(false, true)) return;
		long sampledAt = System.currentTimeMillis();
		try {
			var members = cluster.members();
			int size = members.size();
			int count = Math.min(size, NODES_PER_POLL);
			int first = offset;
			var targets = IntStream.range(0, count).mapToObj(index -> members.get((first + index) % size)).toList();
			if (size > 0) offset = (first + count) % size;
			var active = members.stream().map(ClusterNode::id).collect(Collectors.toSet());
			boolean standalone = app.cluster() == null;
			var identities = members.stream().map(node -> WorkloadIdentity.node(node, standalone)).filter(Objects::nonNull)
					.collect(Collectors.groupingBy(identity -> identity, Collectors.counting()));
			var requests = targets.stream().map(node -> {
				String identity = WorkloadIdentity.node(node, standalone);
				String stable = identity != null && identities.get(identity) == 1L ? identity : null;
				return NodeWorkloads.inspect(app, node)
					.handle((sample, failure) -> new Observation(node.id(), stable, sample));
			}).toList();
			ClusterInspection.gather(requests).whenComplete((observations, failure) -> {
				if (closed || failure != null) {
					polling.set(false);
					return;
				}
				long receivedAt = System.currentTimeMillis();
				try { app.runOnWorker(ignored -> record(sampledAt, receivedAt, observations, active)); }
				catch (RuntimeException rejected) { pollFailed(); }
			});
		} catch (RuntimeException failure) { pollFailed(); }
	}

	private void pollFailed() {
		state = "poll_error";
		polling.set(false);
	}

	void record(long sampledAt, long receivedAt, List<Observation> observations, java.util.Set<String> active) {
		try {
			if (closed) return;
			long start = bucketStart(sampledAt, FINE_MS);
			if (start < pendingAt) return;
			if (start != pendingAt) flush(start, System.currentTimeMillis());
			tcpBaselines.keySet().retainAll(active);
			if (tcpDetails != null) tcpDetails.prune(active);
			for (var observation : observations) {
				var sample = observation.sample();
				var id = observation.nodeId();
				if (sample == null) {
					tcpBaselines.remove(id);
					if (tcpDetails != null) tcpDetails.gap(id);
					continue;
				}
				var bucket = pending.computeIfAbsent(id, ignored -> new Accumulator());
				bucket.polls++;
				if (observation.identity() != null) bucket.identity = observation.identity();
				rolling(bucket, Kind.CONSUMERS, sample.consumers(), "consumers", "topic", "messagesPerSecond");
				rolling(bucket, Kind.HTTP, sample.http(), "servers", "id", "requestsPerSecond");
				tcp(bucket, id, observation.identity(), sample.tcp(), receivedAt);
			}
			if (tcpDetails != null) tcpDetails.flushClosed(receivedAt);
		} catch (RuntimeException failure) {
			state = "poll_error";
		} finally {
			polling.set(false);
		}
	}

	private void flush(long nextStart, long now) {
		var reports = new ArrayList<Report>();
		for (var entry : pending.entrySet()) {
			var bucket = entry.getValue();
			if (bucket.parts.isEmpty()) continue;
			if (bucket.identity != null) bucket.parts.put(new Series(Metric.GATEWAY_REQUESTS, bucket.identity, null, null), 1L);
			var parts = bucket.parts.entrySet().stream().map(item -> new Count(item.getKey(), item.getValue())).toList();
			long covered = Math.min(FINE_MS, (long) bucket.polls * POLL_MS);
			reports.add(new Report(entry.getKey(), FINE_SECONDS, List.of(new Bucket(pendingAt, pendingAt + FINE_MS, covered,
					covered < FINE_MS, parts))));
		}
		pending.clear();
		pendingAt = nextStart;
		try {
			store.maintain(now);
			if (!reports.isEmpty()) state = store.ingest(reports, now) ? "budget_rejected" : "ok";
		} catch (IOException failure) {
			if (!"disk_error".equals(state)) app.logger().warn("Could not write node workload history");
			state = "disk_error";
		}
	}

	static boolean alive(JsonObject row) {
		String value = row.getString("state");
		return "listening".equals(value) || "stopping".equals(value);
	}

	private static void rolling(Accumulator bucket, Kind kind, JsonObject sample, String rows, String key, String rateField) {
		if (sample.getBoolean("partial", false)) return;
		var rates = new Aggregate();
		for (var row : sample.getJsonArray(rows).streamAsJsonObject().toList()) {
			if (kind == Kind.HTTP && !alive(row)) continue;
			JsonObject metrics = kind == Kind.CONSUMERS ? row.getJsonObject("metrics") : row;
			Double rate = metrics == null ? null : metrics.getDouble(rateField);
			rates.add(rate);
			if (rates.items <= ITEMS_PER_KIND) bucket.add(kind, row.getString(key), row.getString("historyKey"), rate, false);
		}
		bucket.add(kind, null, null, rates.value(), rates.partial());
	}

	private void tcp(Accumulator bucket, String id, String identity, JsonObject sample, long receivedAt) {
		if (sample.getBoolean("partial", false)) {
			tcpBaselines.remove(id);
			if (tcpDetails != null) tcpDetails.gap(id);
			return;
		}
		var before = tcpBaselines.getOrDefault(id, Map.of());
		var next = new HashMap<String, Listener>();
		var rates = new Aggregate();
		var rows = sample.getJsonArray("servers").streamAsJsonObject().toList();
		for (var row : rows) {
			String key = row.getString("id");
			boolean active = alive(row);
			var prior = before.get(key);
			if (!active && prior == null) continue;
			var value = new Listener(row.getLong("bytesRead"), row.getLong("bytesWritten"), row.getLong("observedAt"));
			if (active && next.size() < ITEMS_PER_KIND) next.put(key, value);
			Double rate = value.rateSince(prior);
			rates.add(rate);
			if (rates.items <= ITEMS_PER_KIND) bucket.add(Kind.TCP, key, row.getString("historyKey"), rate, false);
		}
		// A vanished listener cannot be measured for the interval in which it disappeared.
		if (before.keySet().stream().anyMatch(key -> rows.stream().noneMatch(row -> key.equals(row.getString("id"))))) rates.add(null);
		tcpBaselines.put(id, next);
		bucket.add(Kind.TCP, null, null, rates.value(), rates.partial());
		if (tcpDetails != null) {
			try { tcpDetails.observe(id, identity, rows, receivedAt); }
			catch (RuntimeException unavailable) { tcpDetails.failedSample(id); }
		}
	}

	Capabilities capabilities() {
		return new Capabilities(true, config.maxQueryBuckets(), config.tiers(), tcpDetails != null);
	}

	Result query(String node, long from, long to, int resolution, String kindName, String key, String historyKey) throws IOException {
		if (node == null || !node.matches("[a-zA-Z0-9_-]{1,128}") || (kindName == null) != (key == null)
				|| key != null && (key.isEmpty() || key.length() > MAX_KEY_LENGTH)
				|| historyKey != null && (key == null || !validIdentity(historyKey))) {
			throw new IllegalArgumentException("Invalid workload history selection");
		}
		Kind selected = kindName == null ? null : Kind.valueOf(kindName);
		boolean standalone = app.cluster() == null;
		long now = System.currentTimeMillis();
		var members = cluster.members();
		var member = members.stream().filter(item -> node.equals(item.id())).findFirst().orElse(null);
		String identity = member == null ? previousIdentity(node, from, to, resolution, now) : WorkloadIdentity.node(member, standalone);
		var matches = identity == null ? List.<ClusterNode>of()
				: members.stream().filter(item -> identity.equals(WorkloadIdentity.node(item, standalone))).toList();
		boolean related = matches.size() == 1;
		String currentNodeId = related ? matches.getFirst().id() : member == null ? null : node;
		var result = store.queryRows(from, to, resolution, related ? null : node, related
				? row -> currentNodeId.equals(row.nodeId()) || identity.equals(legacySources.get(row.nodeId()))
						|| row.counts().stream().anyMatch(count -> count.series().metric() == Metric.GATEWAY_REQUESTS
								&& identity.equals(count.series().fromNodeId())) : null,
				series -> series.metric() != Metric.GATEWAY_REQUESTS && (series.fromNodeId() == null
						|| selected != null && selected.metric == series.metric() && (key.equals(series.fromNodeId())
								|| historyKey != null && historyKey.equals(series.toNodeId()))),
				now);
		Map<Long, TcpListenerWorkloadHistory.Metrics> tcp = Map.of();
		String tcpCollectionState = null;
		if (selected == Kind.TCP && tcpDetails != null && key.startsWith(node + ":")) {
			tcpCollectionState = tcpDetails.state();
			try { tcp = tcpDetails.query(from, to, resolution, key, historyKey, related ? identity : null, now); }
			catch (IllegalArgumentException limited) { tcpCollectionState = "query_limited"; }
			catch (IOException unavailable) { tcpCollectionState = "disk_error"; }
		}
		var tcpMetrics = tcp;
		var points = result.buckets().stream().map(point -> {
			var counts = point.sources().stream().flatMap(row -> row.counts().stream()).toList();
			var aggregates = new EnumMap<Kind, Rate>(Kind.class);
			for (var kind : Kind.values()) aggregates.put(kind, rate(counts, kind, true, resolution));
			boolean previous = point.sources().stream().anyMatch(row -> currentNodeId != null && !currentNodeId.equals(row.nodeId()) && !row.counts().isEmpty());
			return new Point(point.startMs(), point.endMs(), aggregates,
					selected == null ? null : rate(counts, selected, false, resolution), previous, tcpMetrics.get(point.startMs()));
		}).toList();
		return new Result(true, state, currentNodeId, selected, key, points, tcpCollectionState);
	}

	private String previousIdentity(String node, long from, long to, int resolution, long now) throws IOException {
		String imported = legacySources.get(node);
		if (imported != null) return imported;
		var result = store.querySeries(from, to, resolution, node, series -> series.metric() == Metric.GATEWAY_REQUESTS, now);
		var identities = result.buckets().stream().flatMap(point -> point.sources().stream())
				.flatMap(row -> row.counts().stream()).map(count -> count.series().fromNodeId()).collect(Collectors.toSet());
		return identities.size() == 1 ? identities.iterator().next() : null;
	}

	private static boolean validIdentity(String value) {
		return value != null && value.matches("[0-9a-f]{64}");
	}

	/** An optional operator-supplied mapping for runtime IDs written before identities were recorded. */
	private static Map<String, String> legacySources(Path path) throws IOException {
		if (!Files.exists(path)) return Map.of();
		if (Files.size(path) > 128 * 1024) throw new IOException("Workload history source map is too large");
		var result = new HashMap<String, String>();
		try {
			for (var entry : new JsonObject(Files.readString(path)).toMap().entrySet()) {
				if (!entry.getKey().matches("[a-zA-Z0-9_-]{1,128}") || !(entry.getValue() instanceof String identity)
						|| !validIdentity(identity)) throw new IOException("Invalid workload history source");
				result.put(entry.getKey(), identity);
			}
		} catch (RuntimeException failure) {
			throw new IOException("Invalid workload history source map", failure);
		}
		return Map.copyOf(result);
	}

	private static Rate rate(List<Count> counts, Kind kind, boolean aggregate, int resolution) {
		double sum = 0;
		long size = 0;
		boolean partial = false;
		for (var count : counts) {
			Series series = count.series();
			if (series.metric() != kind.metric || (series.fromNodeId() == null) != aggregate) continue;
			switch (series.component()) {
				case SUM -> sum += count.total();
				case SAMPLES -> size += count.total();
				case PARTIAL -> partial = true;
				default -> { }
			}
		}
		return size == 0 ? new Rate(null, 0, false)
				: new Rate(sum / RATE_SCALE / size, size, partial || size * POLL_MS < resolution * 1000L);
	}

	@Override public synchronized void close() {
		if (closed) return;
		closed = true;
		if (timer >= 0) app.cancel(timer);
		if (tcpDetails != null) tcpDetails.close();
		try { store.close(); } catch (IOException failure) { app.logger().warn("Could not close node workload history"); }
	}

	/**
	 * Combines sampled workloads before writing an interval of history.
	 */
	private static final class Accumulator {
		private final Map<Series, Long> parts = new HashMap<>();
		private int polls;
		private String identity;

		void add(Kind kind, String key, String historyKey, Double value, boolean partial) {
			if (value == null || !Double.isFinite(value) || value < 0 || key != null && key.length() > MAX_KEY_LENGTH) return;
			long amount = Math.round(value * RATE_SCALE);
			if (amount > 0) merge(kind, key, historyKey, SUM, amount);
			merge(kind, key, historyKey, SAMPLES, 1);
			if (partial) merge(kind, key, historyKey, PARTIAL, 1);
		}

		private void merge(Kind kind, String key, String historyKey, int component, long amount) {
			parts.merge(new Series(kind.metric, key, historyKey, null, component), amount,
					(left, right) -> Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right);
		}
	}

	/**
	 * Accumulates the measurements needed to calculate a workload rate.
	 */
	private static final class Aggregate {
		private int measured;
		private int items;
		private double sum;

		void add(Double value) {
			items++;
			if (value == null || !Double.isFinite(value) || value < 0) return;
			measured++;
			sum += value;
		}
		Double value() { return measured == 0 && items != 0 ? null : Double.valueOf(sum); }
		boolean partial() { return items != measured; }
	}

	/**
	 * Keeps the previous listener byte reading for comparing successive samples.
	 */
	private record Listener(long read, long written, long at) {
		Double rateSince(Listener before) {
			if (before == null || at <= before.at || at - before.at > 60_000 || read < before.read || written < before.written) return null;
			return ((double) (read - before.read) + (written - before.written)) * 1000 / (at - before.at) / 1024;
		}
	}

	/**
	 * Associates a workload reading with its source node and instance.
	 */
	record Observation(String nodeId, String identity, NodeWorkloads sample) {}
	/**
	 * Selects the resource and operation group included in a workload query.
	 */
	enum Kind {
		CONSUMERS(Metric.EVENTBUS), HTTP(Metric.HTTP), TCP(Metric.TCP);
		private final Metric metric;
		Kind(Metric metric) { this.metric = metric; }
	}
	/**
	 * Reports which workload resolutions and detailed listener measurements are available.
	 */
	record Capabilities(boolean enabled, int maxQueryBuckets, List<TrendConfig.Tier> tiers, boolean tcpListenerMetricsEnabled) {}
	/**
	 * Returns workload history for the selected source with its collection state.
	 */
	record Result(boolean enabled, String collectionState, String currentNodeId, Kind kind, String key, List<Point> buckets,
			@JsonInclude(JsonInclude.Include.NON_NULL) String tcpCollectionState) {}
	/**
	 * Groups observed workload rates for one time bucket.
	 */
	record Point(long fromMs, long toMs, Map<Kind, Rate> rates, Rate resource, boolean previousInstance,
			@JsonInclude(JsonInclude.Include.NON_NULL) TcpListenerWorkloadHistory.Metrics tcp) {}
	/**
	 * Reports an observed rate and the sample count and completeness behind it.
	 */
	record Rate(Double value, long samples, boolean partial) {}
}
