package com.approok.management;

import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.NodeGcHistory;
import com.approok.core.cluster.NodeResourceBuffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.ResourceHistoryConfig;

/** Polls actual source samples independently from event collection and the instantaneous Nodes view. */
final class ResourceHistoryService implements AutoCloseable {
	private static final int MAX_PER_POLL = 64;
	private static final int MAX_TRACKED = 256;
	private static final List<Metric> METRICS = java.util.Arrays.stream(ResourceHistoryStore.Metric.values())
			.filter(metric -> metric.family().equals("jvm") || metric.family().equals("environment"))
			.map(metric -> new Metric(metric.name(), metric.family(), metric.unit())).toList();
	private final AppRookApplication app;
	private final ClusterInspection cluster;
	private final ResourceHistoryConfig config;
	private final ResourceHistoryStore store;
	private final AtomicBoolean polling = new AtomicBoolean();
	private volatile Snapshot snapshot = new Snapshot("waiting", null, null, 0, Map.of());
	private volatile boolean closed;
	private int offset;
	private long timer = -1;

	ResourceHistoryService(AppRookApplication app, ResourceHistoryConfig config) throws IOException {
		this.app = app;
		this.config = config;
		cluster = new ClusterInspection(app);
		var clusterConfig = app.getClusterConfig();
		store = new ResourceHistoryStore(config, clusterConfig == null ? app.name() : clusterConfig.getClusterName());
	}

	synchronized void start() {
		if (!closed && timer < 0) timer = app.periodic(ignored -> poll(), 100, config.pollIntervalMs());
	}

	private void poll() {
		if (closed || !polling.compareAndSet(false, true)) return;
		try {
			var members = cluster.members();
			int size = members.size();
			int count = Math.min(size, MAX_PER_POLL);
			int first = offset;
			var active = members.stream().map(ClusterNode::id).collect(java.util.stream.Collectors.toSet());
			var selected = IntStream.range(0, count).mapToObj(i -> members.get((first + i) % size)).toList();
			offset = size == 0 ? 0 : (first + count) % size;
			var previous = snapshot;
			var futures = selected.stream().map(node -> {
				var old = previous.sources().get(node.id());
				long after = old == null ? 0 : old.cursor();
				long gcAfter = old == null ? 0 : old.gcCursor();
				var request = new JsonObject().put("after", after);
				if (config.gc().enabled()) request.put("gcAfter", gcAfter);
				return cluster.request(node, NodeResourceBuffer.topic(node.id()), request,
						payload -> decode(node.id(), after, gcAfter, payload))
						.handle((report, failure) -> new Observation(node.id(), safeName(node), report, after, gcAfter));
			}).toList();
			ClusterInspection.gather(futures).whenComplete((reports, failure) -> {
				if (closed) { polling.set(false); return; }
				try { app.runOnWorker(ignored -> persist(reports, active, size - count, failure)); }
				catch (RuntimeException rejected) { failPoll(); }
			});
		} catch (RuntimeException failure) { failPoll(); }
	}

	private void persist(List<Observation> reports, Set<String> active, int omitted, Throwable failure) {
		if (closed) { polling.set(false); return; }
		if (failure != null) { failPoll(); return; }
		long now = System.currentTimeMillis();
		var previous = snapshot;
		var inputs = reports.stream().filter(value -> value.report() != null
				&& (!value.report().readings().isEmpty() || value.report().gc() != null && !value.report().gc().slices().isEmpty()))
				.map(value -> new ResourceHistoryStore.Input(value.name(), value.report())).toList();
		String state;
		boolean persisted = false;
		try {
			persisted = store.ingest(inputs, now);
			state = !persisted ? "budget_rejected" : omitted > 0 || reports.stream().anyMatch(value -> value.report() == null || gap(value) || gcGap(value))
					? "partial" : "ok";
		} catch (IOException | RuntimeException invalid) {
			state = "disk_error";
			if (!state.equals(previous.state())) app.logger().warn("Resource history write unavailable");
		}
		try {
			var sources = new LinkedHashMap<String, Seen>();
			for (var item : reports) {
				var report = item.report();
				var old = previous.sources().get(item.nodeId());
				if (report == null) {
					sources.put(item.nodeId(), new Seen(null, "missing", item.after(), old == null ? null : old.lastMeasuredAt(), item.gcAfter(), "missing"));
				} else {
					var settings = report.settings();
					Long sampleAt = report.readings().isEmpty() ? old == null ? null : old.lastMeasuredAt() : Long.valueOf(report.readings().getLast().sample().measuredAt());
					var gc = report.gc();
					long gcCursor = persisted && gc != null ? gc.lastSequence() : item.gcAfter();
					String gcState = !config.gc().enabled() ? "disabled" : gc == null ? "unsupported"
							: gc.state() == NodeGcHistory.State.OBSERVING && (!persisted || gcGap(item)) ? "partial"
							: gc.state().name().toLowerCase(java.util.Locale.ROOT);
					boolean hasGc = gc != null && gc.state() != NodeGcHistory.State.DISABLED;
					String sourceState = !settings.enabled() || !settings.jvmEnabled() && !settings.environmentEnabled() && !hasGc ? "disabled"
							: !persisted || gap(item) || gcGap(item) ? "partial"
							: sampleAt == null && gcCursor == 0 ? "waiting" : "reported";
					sources.put(item.nodeId(), new Seen(settings, sourceState, persisted ? report.lastSequence() : item.after(), sampleAt, gcCursor, gcState));
				}
			}
			previous.sources().entrySet().stream().filter(entry -> active.contains(entry.getKey()) && !sources.containsKey(entry.getKey()))
					.limit(MAX_TRACKED - sources.size()).forEach(entry -> sources.put(entry.getKey(), entry.getValue()));
			Long successful = persisted && !inputs.isEmpty() ? Long.valueOf(now) : previous.lastSuccessfulAt();
			long rejections = previous.budgetEpisodes() + (state.equals("budget_rejected") && !state.equals(previous.state()) ? 1 : 0);
			snapshot = new Snapshot(state, now, successful, rejections, Map.copyOf(sources));
		} finally { polling.set(false); }
	}

	private void failPoll() {
		var old = snapshot;
		snapshot = new Snapshot("poll_error", System.currentTimeMillis(), old.lastSuccessfulAt(), old.budgetEpisodes(), old.sources());
		polling.set(false);
	}

	private static boolean gap(Observation item) { return item.report() != null && item.report().firstSequence() > item.after() + 1; }

	private static boolean gcGap(Observation item) {
		return item.report() != null && item.report().gc() != null && item.report().gc().firstSequence() > item.gcAfter() + 1;
	}

	private static NodeResourceBuffer.Report decode(String nodeId, long after, long gcAfter, Buffer payload) {
		if (payload == null || payload.length() > NodeResourceBuffer.MAX_REPORT_BYTES) throw new IllegalArgumentException("Resource report exceeds limit");
		var report = Json.decodeValue(payload, NodeResourceBuffer.Report.class);
		if (report == null || !nodeId.equals(report.nodeId()) || report.settings() == null || report.readings() == null
				|| report.readings().size() > 256 || report.firstSequence() < 0 || report.lastSequence() < report.firstSequence()
				|| report.lastSequence() < after) throw new IllegalArgumentException("Invalid resource report");
		var settings = report.settings();
		long previous = Math.max(after, report.firstSequence() - 1);
		for (var reading : report.readings()) {
			if (reading == null || reading.sample() == null || reading.sequence() != previous + 1 || reading.sequence() > report.lastSequence()
					|| !settings.enabled() || settings.sampleIntervalMs() == null || settings.sampleIntervalMs() < 1000
					|| !settings.jvmEnabled() && reading.sample().jvm() != null || !settings.environmentEnabled() && reading.sample().environment() != null) {
				throw new IllegalArgumentException("Invalid resource reading");
			}
			previous = reading.sequence();
		}
		if (previous != report.lastSequence()) throw new IllegalArgumentException("Resource report has an incomplete cursor");
		if (report.gc() != null) validateGc(report.gc(), gcAfter, settings.enabled());
		return report;
	}

	private static void validateGc(NodeGcHistory.Report gc, long after, boolean historyEnabled) {
		if (gc.state() == null || gc.slices() == null || gc.slices().size() > 256 || gc.firstSequence() < 0
				|| gc.lastSequence() < gc.firstSequence() || gc.lastSequence() < after) throw new IllegalArgumentException("Invalid GC report");
		var loss = gc.loss();
		if (loss != null && (loss.fromMs() < 0 || loss.toMs() <= loss.fromMs() || loss.fromMs() % 1000 != 0 || loss.toMs() % 1000 != 0))
			throw new IllegalArgumentException("Invalid GC loss range");
		long previous = Math.max(after, gc.firstSequence() - 1);
		for (var slice : gc.slices()) {
			if (slice == null || !historyEnabled || gc.state() == NodeGcHistory.State.DISABLED || gc.state() == NodeGcHistory.State.UNSUPPORTED
					|| slice.sequence() != previous + 1 || slice.startMs() < 0 || slice.startMs() % 1000 != 0
					|| slice.observedSeconds() < 0 || slice.observedSeconds() > 1 || slice.count() < 0 || slice.count() > 1_000_000
					|| slice.maxNanos() < 0 || slice.totalNanos() < slice.maxNanos() || slice.totalNanos() > 86_400_000_000_000L
					|| slice.count() == 0 && (slice.totalNanos() != 0 || slice.observedSeconds() == 0))
				throw new IllegalArgumentException("Invalid GC slice");
			previous = slice.sequence();
		}
		if (previous != gc.lastSequence()) throw new IllegalArgumentException("GC report has an incomplete cursor");
	}

	Result query(String id, Long from, Long to, Integer resolution) throws IOException {
		if (id == null || !id.matches("[a-zA-Z0-9_-]{1,128}")) throw new IllegalArgumentException("A valid nodeId is required");
		long now = System.currentTimeMillis();
		var current = snapshot;
		var archived = store.archived();
		var live = new HashMap<String, String>();
		cluster.members().forEach(node -> live.put(node.id(), safeName(node)));
		var record = archived.stream().filter(source -> id.equals(source.nodeId())).findFirst().orElse(null);
		Source source = describe(id, live.get(id), current.sources().get(id), record);
		var related = new HashMap<String, Source>();
		related.put(id, source);
		for (var previous : archived) if (source.name().equals(previous.name())) related.put(previous.nodeId(),
				describe(previous.nodeId(), live.get(previous.nodeId()), current.sources().get(previous.nodeId()), previous));
		List<ResourceHistoryStore.Point> points = from == null ? List.of() : store.query(id, from, to, resolution, now);
		return new Result(true, now, settings(), current.state(), source,
				related.values().stream().sorted(Comparator.comparing(Source::active).reversed().thenComparing(Source::lastMeasuredAt,
						Comparator.nullsLast(Comparator.reverseOrder()))).toList(), METRICS, points);
	}

	private Source describe(String id, String name, Seen live, ResourceHistoryStore.Archived saved) {
		var settings = live == null ? null : live.settings();
		boolean active = name != null;
		String state = active ? live == null ? "waiting" : live.state() : saved == null ? "missing" : "historical";
		String gcState = !active && saved != null && saved.gc() ? "historical" : !config.gc().enabled() ? "disabled"
				: !active ? "missing" : live == null ? "waiting" : live.gcState();
		return new Source(id, active ? name : saved == null ? id : saved.name(), active, state,
				settings == null ? saved != null && saved.jvm() : settings.jvmEnabled(),
				settings == null ? saved != null && saved.environment() : settings.environmentEnabled(),
				settings == null ? null : settings.sampleIntervalMs(),
				live != null && live.lastMeasuredAt() != null ? live.lastMeasuredAt() : saved == null ? null : Long.valueOf(saved.lastMeasuredAt()), gcState);
	}

	private static String safeName(ClusterNode node) {
		String name = node.name();
		return name != null && name.matches("[\\p{L}\\p{N} _.-]{1,128}") ? name : node.id();
	}

	Settings settings() { return new Settings(config.pollIntervalMs(), config.maxPendingSamples(), config.maxDiskBytes(),
			config.maxSeries(), config.maxQueryBuckets(), config.tiers(), config.gc()); }
	Health health() {
		var latest = snapshot;
		return new Health(latest.state(), latest.checkedAt(), latest.lastSuccessfulAt(), latest.budgetEpisodes(), store.usage());
	}

	@Override public synchronized void close() {
		if (closed) return;
		closed = true;
		if (timer >= 0) app.cancel(timer);
		try { store.close(); } catch (IOException failure) { app.logger().warn("Could not close resource history store"); }
	}

	/**
	 * Holds one node's resource report and the cursors used to fetch measurements and JVM pauses.
	 */
	private record Observation(String nodeId, String name, NodeResourceBuffer.Report report, long after, long gcAfter) {}
	/**
	 * Holds collection progress and the last state seen for each resource source.
	 */
	private record Snapshot(String state, Long checkedAt, Long lastSuccessfulAt, long budgetEpisodes, Map<String, Seen> sources) {}
	/**
	 * Keeps a node's collection status and independent measurement and pause cursors.
	 */
	private record Seen(NodeResourceBuffer.Settings settings, String state, long cursor, Long lastMeasuredAt, long gcCursor, String gcState) {}
	/**
	 * Describes the name, family, and unit of a resource measurement.
	 */
	record Metric(String name, String family, String unit) {}
	/**
	 * Reports the storage and polling limits for node resource history.
	 */
	record Settings(int pollIntervalMs, int maxPendingSamples, long maxDiskBytes, int maxSeries, int maxQueryBuckets,
			List<ResourceHistoryConfig.Tier> tiers, ResourceHistoryConfig.Gc gc) {}
	/**
	 * Summarizes resource history collection and storage status.
	 */
	record Health(String state, Long checkedAt, Long lastSuccessfulAt, long budgetEpisodes, ResourceHistoryStore.Usage storage) {}
	/**
	 * Describes the availability and measurement sources of one node or archived instance.
	 */
	record Source(String nodeId, String name, boolean active, String state, boolean jvm, boolean environment,
			Integer sampleIntervalMs, Long lastMeasuredAt, String gcState) {}
	/**
	 * Returns resource history or available sources with the collector's current state.
	 */
	record Result(boolean enabled, long observedAt, Settings settings, String collectionState, Source source, List<Source> instances,
			List<Metric> metrics, List<ResourceHistoryStore.Point> buckets) {}
}
