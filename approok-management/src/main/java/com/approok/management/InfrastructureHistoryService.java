package com.approok.management;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.cache.InfrastructureHistorySampler;
import com.approok.cache.InfrastructureHistorySampler.Kind;
import com.approok.cache.InfrastructureHistorySampler.Placement;
import com.approok.cache.InfrastructureHistorySampler.Report;
import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.InfrastructureHistoryConfig;
import com.approok.core.telemetry.ProducerHistorySource;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.type.CacheMode;
import com.approok.core.worker.QueueWorkerHistorySource.Window;
import com.approok.management.ResourceHistoryStore.GaugeReading;
import com.approok.management.ResourceHistoryStore.InfrastructureInput;
import com.approok.management.ResourceHistoryStore.InfrastructureResource;
import com.approok.management.ResourceHistoryStore.Metric;
import com.approok.management.ResourceHistoryStore.WorkerCounters;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Collects bounded registration gauges. Histories are per runtime, resource and placement. */
final class InfrastructureHistoryService implements AutoCloseable {
	private static final int NODES_PER_POLL = 32;
	private static final int MAX_TRACKED_NODES = 256;
	private final AppRookApplication app;
	private final InfrastructureHistoryConfig config;
	private final ClusterInspection cluster;
	private final ResourceHistoryStore store;
	private final AtomicBoolean polling = new AtomicBoolean();
	private volatile Snapshot snapshot = new Snapshot("waiting", null, 0, Map.of());
	private volatile boolean closed;
	private long timer = -1;
	private int offset;

	InfrastructureHistoryService(AppRookApplication app, InfrastructureHistoryConfig config) throws IOException {
		this.app = app;
		this.config = config;
		cluster = new ClusterInspection(app);
		var clusterConfig = app.getClusterConfig();
		String name = clusterConfig == null ? app.name() : clusterConfig.getClusterName();
		store = new ResourceHistoryStore(config.storage(), name + "/infrastructure-gauges-v1");
	}

	synchronized void start() {
		if (!closed && timer < 0) timer = app.periodic(ignored -> poll(), 100, config.storage().pollIntervalMs());
	}

	private void poll() {
		if (closed || !polling.compareAndSet(false, true)) return;
		try {
			var members = cluster.members();
			var active = new HashSet<String>();
			members.forEach(node -> active.add(node.id()));
			int size = members.size();
			int count = Math.min(NODES_PER_POLL, size);
			var previous = snapshot;
			var requests = new ArrayList<CompletableFuture<Observation>>(count);
			for (int i = 0; i < count; i++) {
				var node = members.get((offset + i) % size);
				var old = previous.nodes().get(node.id());
				long after = old == null ? 0 : old.cursor();
				requests.add(fetch(node, after, InfrastructureHistoryConfig.MAX_REPORT_SAMPLES, null, false)
						.thenApply(result -> new Observation(node.id(), safeName(node), after, result.report(), result.incomplete())));
			}
			offset = size == 0 ? 0 : (offset + count) % size;
			ClusterInspection.gather(requests).whenComplete((reports, failure) -> {
				if (closed) { polling.set(false); return; }
				if (failure != null) { failed(); return; }
				try { app.runOnWorker(ignored -> persist(reports, active, size > count)); }
				catch (RuntimeException unavailable) { failed(); }
			});
		} catch (RuntimeException unavailable) { failed(); }
	}

	private CompletableFuture<Pages> fetch(ClusterNode node, long after, int remaining, Report prior, boolean incomplete) {
		var request = new JsonObject().put("after", after).put("limit", remaining)
				.put("includeCacheRates", config.cacheRatesEnabled()).put("includeQueueRates", config.queueRatesEnabled())
				.put("includeQueueWorkers", config.queueWorkerHistoryEnabled()).put("includeProducerHistory", config.producerHistoryEnabled());
		return cluster.request(node, InfrastructureHistorySampler.topic(node.id()), request, InfrastructureHistoryService::copyReport)
				.thenApplyAsync(bytes -> decode(node.id(), after, remaining, bytes), app.getWorkerEventLoopGroup())
				.handle((page, failure) -> {
					if (failure != null || prior != null && !prior.settings().equals(page.settings()))
						return CompletableFuture.completedFuture(new Pages(prior, true));

					boolean lost = incomplete || page.firstSequence() > after + 1;
					int allowance = remaining - page.samples().size();
					var combined = page;
					if (prior != null) {
						var samples = new ArrayList<>(prior.samples());
						samples.addAll(page.samples());
						combined = new Report(node.id(), page.settings(), prior.firstSequence(), page.cursor(), List.copyOf(samples), page.hasMore());
					}
					if (page.hasMore() && allowance > 0 && !closed)
						return fetch(node, page.cursor(), allowance, combined, lost);
					return CompletableFuture.completedFuture(new Pages(combined, lost));
				}).thenCompose(next -> next);
	}

	private void persist(List<Observation> reports, Set<String> active, boolean partial) {
		try {
			if (closed) return;
			var previous = snapshot;
			var readings = new LinkedHashMap<InfrastructureResource, InfrastructureInput>();
			for (var observation : reports) {
				var report = observation.report();
				if (report == null) { partial = true; continue; }
				partial |= observation.incomplete();
				for (var sample : report.samples()) {
					partial |= sample.partial();
					for (var value : sample.resources()) {
						if (!storageEnabled(value.kind())) continue;
						var resource = resource(observation, value.kind(), value.mode(), value.placement(), value.name());
						var gauges = new EnumMap<Metric, Double>(Metric.class);
						gauges.put(value.kind() == Kind.QUEUE ? Metric.QUEUE_WAITING : Metric.CACHE_ENTRIES, (double) value.entries());
						if (value.pendingReplication() != null) gauges.put(Metric.CACHE_PENDING, value.pendingReplication().doubleValue());
						add(readings, resource, report, new GaugeReading(sample.sequence(), sample.measuredAt(), gauges, sample.partial()));
					}
					if (config.cacheRatesEnabled()) {
						partial |= sample.cacheRatesPartial();
						for (var rate : sample.cacheRates()) {
							var resource = resource(observation, Kind.CACHE, rate.mode(), Placement.CALLER, rate.name());
							double perSecond = 1_000_000_000.0 / rate.observedNanos();
							var rates = Map.of(Metric.CACHE_READS_PER_SECOND, rate.reads() * perSecond,
									Metric.CACHE_WRITES_PER_SECOND, rate.writes() * perSecond);
							add(readings, resource, report, new GaugeReading(sample.sequence(), rate.measuredAt(), rates,
									sample.cacheRatesPartial(), rate.observedNanos()));
						}
					}
					if (config.queueRatesEnabled()) {
						partial |= sample.queueRatesPartial();
						for (var rate : sample.queueRates()) {
							var resource = resource(observation, Kind.QUEUE, rate.mode(), Placement.CALLER, rate.name());
							double perSecond = 1_000_000_000.0 / rate.observedNanos();
							var rates = Map.of(Metric.QUEUE_ENQUEUE_PER_SECOND, rate.enqueued() * perSecond,
									Metric.QUEUE_DEQUEUE_PER_SECOND, rate.dequeued() * perSecond);
							add(readings, resource, report, new GaugeReading(sample.sequence(), rate.measuredAt(), rates,
									sample.queueRatesPartial(), rate.observedNanos()));
						}
					}
					if (config.queueWorkerHistoryEnabled()) {
						partial |= sample.workersPartial();
						for (var window : sample.workerWindows()) {
							var resource = resource(observation, Kind.QUEUE, window.mode(), Placement.WORKER, window.name(), window.instanceId());
							Map<Metric, Double> load = window.waiting() == null ? Map.of()
									: Map.of(Metric.QUEUE_WORKER_WAITING, window.waiting().doubleValue(),
											Metric.QUEUE_WORKER_RUNNING, window.running().doubleValue());
							var outcomes = new WorkerCounters(window.completed(), window.failed(), window.latency(), window.observedNanos(),
									window.measuredAt(), sample.workersPartial());
							add(readings, resource, report, new GaugeReading(sample.sequence(), window.measuredAt(), load,
									sample.workersPartial(), 0, outcomes));
						}
					}
					if (config.producerHistoryEnabled()) {
						partial |= sample.producerPartial();
						var producer = sample.producer();
						if (producer != null) {
							var resource = resource(observation, Kind.PRODUCER, null, Placement.PRODUCER, "telemetry-producer", producer.instanceId());
							add(readings, resource, report, producerReading(sample, producer));
						}
					}
				}
			}
			long now = System.currentTimeMillis();
			boolean committed = false;
			String state;
			try {
				committed = store.ingestInfrastructure(List.copyOf(readings.values()), now);
				state = !committed ? "budget_rejected" : partial ? "partial" : "ok";
			} catch (IOException | RuntimeException unavailable) {
				state = "disk_error";
				if (!state.equals(previous.state())) app.logger().warn("Infrastructure history storage unavailable");
			}
			var sources = new LinkedHashMap<String, Seen>();
			for (var observation : reports) {
				var report = observation.report();
				long cursor = committed && report != null ? report.cursor() : observation.after();
				var prior = previous.nodes().get(observation.nodeId());
				sources.put(observation.nodeId(), new Seen(cursor, report == null ? null : report.settings(), producerEpoch(report, prior)));
			}
			previous.nodes().forEach((id, seen) -> {
				if (sources.size() < MAX_TRACKED_NODES && active.contains(id)) sources.putIfAbsent(id, seen);
			});
			Long stored = committed && !readings.isEmpty() ? Long.valueOf(now) : previous.lastStoredAt();
			long rejections = previous.budgetEpisodes() + (state.equals("budget_rejected") && !state.equals(previous.state()) ? 1 : 0);
			snapshot = new Snapshot(state, stored, rejections, Map.copyOf(sources));
		} catch (RuntimeException unavailable) {
			failed();
		} finally { polling.set(false); }
	}

	private static String producerEpoch(Report report, Seen prior) {
		if (report == null || !report.settings().producerHistoryEnabled()) return null;
		String current = prior == null ? null : prior.producerInstanceId();
		for (var sample : report.samples()) {
			if (!sample.producerPartial()) current = sample.producer() == null ? null : sample.producer().instanceId();
		}
		return current;
	}

	private static void add(Map<InfrastructureResource, InfrastructureInput> readings, InfrastructureResource resource,
			Report report, GaugeReading reading) {
		readings.computeIfAbsent(resource, ignored -> new InfrastructureInput(resource, report.settings().sampleIntervalMs(), new ArrayList<>()))
				.readings().add(reading);
	}

	private static GaugeReading producerReading(InfrastructureHistorySampler.Sample sample, ProducerHistorySource.Reading producer) {
		var values = new EnumMap<Metric, Double>(Metric.class);
		values.put(Metric.PRODUCER_QUEUE_DEPTH, (double) producer.depth());
		values.put(Metric.PRODUCER_QUEUE_CAPACITY, (double) producer.capacity());
		var rates = producer.rates();
		if (rates != null) {
			double perSecond = 1_000_000_000.0 / rates.observedNanos();
			values.put(Metric.PRODUCER_SUBMITTED_PER_SECOND, rates.submitted() * perSecond);
			values.put(Metric.PRODUCER_DROPPED_PER_SECOND, rates.dropped() * perSecond);
		}
		return new GaugeReading(sample.sequence(), producer.measuredAt(), values, sample.producerPartial(),
				rates == null ? 0 : rates.observedNanos());
	}

	private void failed() {
		var previous = snapshot;
		snapshot = new Snapshot("poll_error", previous.lastStoredAt(), previous.budgetEpisodes(), previous.nodes());
		polling.set(false);
	}

	private static byte[] copyReport(Buffer buffer) {
		if (buffer == null || buffer.length() > InfrastructureHistorySampler.MAX_REPORT_BYTES) throw invalid();
		return buffer.getBytes();
	}

	private static Report decode(String id, long after, int limit, byte[] bytes) {
		var report = Json.decodeValue(new String(bytes, StandardCharsets.UTF_8), Report.class);
		if (report == null || !id.equals(report.nodeId()) || report.settings() == null || report.samples() == null
				|| report.firstSequence() < 0 || report.cursor() < after || report.samples().size() > limit
				|| report.hasMore() && report.samples().isEmpty())
			throw invalid();
		var policy = report.settings();
		boolean enabled = policy.queuesEnabled() || policy.cachesEnabled() || policy.cacheRatesEnabled() || policy.queueRatesEnabled()
				|| policy.queueWorkerHistoryEnabled() || policy.producerHistoryEnabled();
		if (enabled ? policy.sampleIntervalMs() < 1000 || policy.sampleIntervalMs() > 60_000
				: !report.samples().isEmpty() || report.firstSequence() != 0 || report.cursor() != after) throw invalid();
		long now = System.currentTimeMillis();
		long sequence = Math.max(after, report.firstSequence() - 1);
		for (var sample : report.samples()) {
			if (sample == null || sample.sequence() != sequence + 1 || sample.measuredAt() <= 0 || sample.measuredAt() > now + 30_000
					|| sample.resources() == null || sample.resources().size() > 64) throw invalid();
			var names = new HashSet<String>();
			for (var value : sample.resources()) {
				if (value == null || value.kind() == null || value.kind() == Kind.PRODUCER
						|| !InfrastructureHistorySampler.validName(value.name()) || !names.add(value.name())
						|| value.mode() == null || value.placement() == null || value.placement() == Placement.CALLER
						|| value.placement() == Placement.WORKER || value.placement() == Placement.PRODUCER || value.entries() < 0
						|| value.kind() == Kind.QUEUE && (!policy.queuesEnabled() || value.pendingReplication() != null
								|| value.placement() != Placement.LOCAL && value.placement() != Placement.PRIMARY)
						|| value.kind() == Kind.CACHE && !policy.cachesEnabled()
						|| value.pendingReplication() != null && (value.placement() != Placement.PRIMARY || value.pendingReplication() < 0))
					throw invalid();
			}
			if (sample.cacheRates().size() + sample.queueRates().size() > 64
					|| !policy.cacheRatesEnabled() && (!sample.cacheRates().isEmpty() || sample.cacheRatesPartial())
					|| !policy.queueRatesEnabled() && (!sample.queueRates().isEmpty() || sample.queueRatesPartial()))
				throw invalid();
			names.clear();
			for (var rate : sample.cacheRates()) {
				if (rate == null || !InfrastructureHistorySampler.validName(rate.name()) || !names.add(rate.name()) || rate.mode() == null
						|| rate.measuredAt() <= 0 || rate.measuredAt() > now + 30_000
						|| rate.observedNanos() <= 0 || rate.observedNanos() > policy.sampleIntervalMs() * 2_000_000L
						|| rate.reads() < 0 || rate.writes() < 0) throw invalid();
			}
			for (var rate : sample.queueRates()) {
				if (rate == null || !InfrastructureHistorySampler.validName(rate.name()) || !names.add(rate.name()) || rate.mode() == null
						|| rate.measuredAt() <= 0 || rate.measuredAt() > now + 30_000
						|| rate.observedNanos() <= 0 || rate.observedNanos() > policy.sampleIntervalMs() * 2_000_000L
						|| rate.enqueued() < 0 || rate.dequeued() < 0) throw invalid();
			}
			if (sample.workerWindows().size() > InfrastructureHistoryConfig.MAX_WORKERS_PER_NODE
					|| !policy.queueWorkerHistoryEnabled() && (!sample.workerWindows().isEmpty() || sample.workersPartial()))
				throw invalid();
			names.clear();
			for (var window : sample.workerWindows()) {
				validateWorker(window, now, policy.sampleIntervalMs());
				if (!names.add(window.instanceId())) throw invalid();
			}
			if (!policy.producerHistoryEnabled() && (sample.producer() != null || sample.producerPartial())) throw invalid();
			if (sample.producer() != null) validateProducer(sample.producer(), now, policy.sampleIntervalMs());
			sequence = sample.sequence();
		}
		if (sequence != report.cursor()) throw invalid();
		return report;
	}

	private static IllegalArgumentException invalid() { return new IllegalArgumentException("Invalid infrastructure history report"); }

	private static void validateWorker(Window window, long now, int sampleIntervalMs) {
		if (window == null || !InfrastructureHistorySampler.validName(window.name()) || !validInstance(window.instanceId()) || window.mode() == null
				|| window.measuredAt() <= 0 || window.measuredAt() > now + 30_000
				|| window.observedNanos() <= 0 || window.observedNanos() > sampleIntervalMs * 2_000_000L
				|| (window.waiting() == null) != (window.running() == null)
				|| window.waiting() != null && (window.waiting() < 0 || window.running() < 0)
				|| window.completed() < 0 || window.failed() < 0 || window.latency() == null
				|| window.latency().length != PerformanceTrendCounters.BIN_COUNT) throw invalid();
		long remaining = Math.addExact(window.completed(), window.failed());
		for (long count : window.latency()) {
			if (count < 0 || count > remaining) throw invalid();
			remaining -= count;
		}
		if (remaining != 0) throw invalid();
	}

	private static void validateProducer(ProducerHistorySource.Reading producer, long now, int sampleIntervalMs) {
		if (!validInstance(producer.instanceId()) || producer.measuredAt() <= 0 || producer.measuredAt() > now + 30_000
				|| producer.depth() < 0 || producer.capacity() <= 0) throw invalid();
		var rates = producer.rates();
		if (rates != null && (rates.submitted() < 0 || rates.dropped() < 0
				|| rates.observedNanos() <= 0 || rates.observedNanos() > sampleIntervalMs * 2_000_000L)) throw invalid();
	}

	private static boolean validInstance(String value) {
		return value != null && value.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
	}

	private static InfrastructureResource resource(Observation source, Kind kind, CacheMode mode, Placement placement, String name) {
		return resource(source, kind, mode, placement, name, null);
	}

	private static InfrastructureResource resource(Observation source, Kind kind, CacheMode mode, Placement placement, String name, String instanceId) {
		try {
			var identifier = String.join(":", source.nodeId(), kind.name(), mode == null ? "" : mode.name(), placement.name(), name);
			if (instanceId != null) identifier += ":" + instanceId;
			var id = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identifier.getBytes(StandardCharsets.UTF_8)));
			return new InfrastructureResource(id, source.nodeId(), source.nodeName(), name, kind, mode, placement, instanceId);
		} catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
	}

	private static String safeName(ClusterNode node) { return InfrastructureHistorySampler.validName(node.name()) ? node.name() : node.id(); }
	private boolean storageEnabled(Kind kind) {
		return switch (kind) {
			case QUEUE -> config.queuesEnabled();
			case CACHE -> config.cachesEnabled();
			case PRODUCER -> false;
		};
	}
	private boolean enabled(Kind kind) {
		return storageEnabled(kind) || switch (kind) {
			case CACHE -> config.cacheRatesEnabled();
			case QUEUE -> config.queueRatesEnabled() || config.queueWorkerHistoryEnabled();
			case PRODUCER -> config.producerHistoryEnabled();
		};
	}

	Settings settings() {
		var storage = config.storage();
		return new Settings(config.queuesEnabled(), config.cachesEnabled(), config.sampleIntervalMs(), storage.pollIntervalMs(),
				config.maxResourcesPerNode(), storage.maxPendingSamples(), storage.maxDiskBytes(), storage.maxSeries(),
				storage.maxQueryBuckets(), storage.tiers(), config.cacheRatesEnabled(), config.queueRatesEnabled(),
				config.queueWorkerHistoryEnabled(), config.workerLimit(), config.producerHistoryEnabled());
	}

	Capabilities capabilities(Kind kind) {
		var state = snapshot;
		var active = new HashMap<String, String>();
		cluster.members().forEach(node -> active.put(node.id(), safeName(node)));
		var list = store.archived().stream().map(ResourceHistoryStore.Archived::resource).filter(resource -> resource != null && resource.kind() == kind)
				.map(resource -> {
					var seen = state.nodes().get(resource.nodeId());
					boolean current = kind != Kind.PRODUCER
							|| seen != null && resource.instanceId() != null && resource.instanceId().equals(seen.producerInstanceId());
					return new Choice(resource, active.containsKey(resource.nodeId()) && current);
				})
				.sorted(Comparator.comparing(Choice::active).reversed().thenComparing(choice -> choice.resource().name())
						.thenComparing(choice -> choice.resource().nodeName()).thenComparing(choice -> choice.resource().id()))
				.toList();
		var nodes = active.entrySet().stream().sorted(Map.Entry.comparingByValue()).map(entry -> {
			var seen = state.nodes().get(entry.getKey());
			Boolean rates = kind == Kind.CACHE && config.cacheRatesEnabled() && seen != null && seen.settings() != null
					? seen.settings().cacheRatesEnabled() : null;
			Boolean queueRates = kind == Kind.QUEUE && config.queueRatesEnabled() && seen != null && seen.settings() != null
					? seen.settings().queueRatesEnabled() : null;
			Boolean workers = kind == Kind.QUEUE && config.queueWorkerHistoryEnabled() && seen != null && seen.settings() != null
					? seen.settings().queueWorkerHistoryEnabled() : null;
			Boolean producer = kind == Kind.PRODUCER && config.producerHistoryEnabled() && seen != null && seen.settings() != null
					? seen.settings().producerHistoryEnabled() : null;
			String status = "unobserved";
			if (seen != null && seen.settings() != null) {
				boolean enabled = switch (kind) {
					case QUEUE -> seen.settings().queuesEnabled() || Boolean.TRUE.equals(queueRates) || Boolean.TRUE.equals(workers);
					case CACHE -> seen.settings().cachesEnabled() || Boolean.TRUE.equals(rates);
					case PRODUCER -> Boolean.TRUE.equals(producer);
				};
				status = enabled ? "enabled" : "disabled";
			}
			return new Node(entry.getKey(), entry.getValue(), status, rates, queueRates, workers, producer);
		}).toList();
		return new Capabilities(enabled(kind), System.currentTimeMillis(), state.state(), settings(), nodes, list);
	}

	Result query(Kind kind, String id, long from, long to, int resolution) throws IOException {
		if (id == null || !id.matches("[a-f0-9]{64}")) throw invalid();
		var selected = store.archived().stream().map(ResourceHistoryStore.Archived::resource)
				.filter(resource -> resource != null && id.equals(resource.id()) && kind == resource.kind()).findFirst().orElse(null);
		long now = System.currentTimeMillis();
		var points = store.query(id, from, to, resolution, now);
		return new Result(enabled(kind), snapshot.state(), selected, selected == null ? List.of()
				: points.stream().map(point -> new Point(point.fromMs(), point.toMs(), point.metrics(), point.worker())).toList());
	}

	Health health() {
		var state = snapshot;
		return new Health(state.state(), state.lastStoredAt(), state.budgetEpisodes(), store.usage());
	}

	@Override public synchronized void close() {
		if (closed) return;
		closed = true;
		if (timer >= 0) app.cancel(timer);
		try { store.close(); }
		catch (IOException unavailable) { app.logger().warn("Could not close infrastructure history storage"); }
	}

	/**
	 * Combines a node's fetched pages and marks when collection stopped before the last page.
	 */
	private record Pages(Report report, boolean incomplete) {}
	/**
	 * Associates a node's history page and status with the cursor used to fetch it.
	 */
	private record Observation(String nodeId, String nodeName, long after, Report report, boolean incomplete) {}
	/**
	 * Holds the last collection state, budget incidents, and per-node cursors.
	 */
	private record Snapshot(String state, Long lastStoredAt, long budgetEpisodes, Map<String, Seen> nodes) {}
	/**
	 * Keeps a node's acknowledged cursor and the settings last seen for that node.
	 */
	private record Seen(long cursor, InfrastructureHistorySampler.Settings settings, String producerInstanceId) {}
	/**
	 * Reports the enabled history sources and their sampling and storage limits.
	 */
	record Settings(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, int pollIntervalMs, int maxResourcesPerNode,
			int maxPendingSamples, long maxDiskBytes, int maxSeries, int maxQueryBuckets, List<ResourceHistoryConfig.Tier> tiers,
			boolean cacheRatesEnabled, boolean queueRatesEnabled, boolean queueWorkerHistoryEnabled, int maxWorkersPerNode,
			boolean producerHistoryEnabled) {}
	/**
	 * Reports collection progress and storage use for infrastructure history.
	 */
	record Health(String state, Long lastStoredAt, long budgetEpisodes, ResourceHistoryStore.Usage storage) {}
	/**
	 * Lists the nodes and infrastructure resources available to query.
	 */
	record Capabilities(boolean enabled, long observedAt, String collectionState, Settings settings, List<Node> nodes, List<Choice> resources) {}
	/**
	 * Marks whether a resource is still active or appears only in history.
	 */
	record Choice(InfrastructureResource resource, boolean active) {}
	/**
	 * Summarizes which infrastructure histories a particular node supplies.
	 */
	record Node(String nodeId, String name, String state, @JsonInclude(JsonInclude.Include.NON_NULL) Boolean cacheRatesEnabled,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean queueRatesEnabled,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean queueWorkerHistoryEnabled,
			@JsonInclude(JsonInclude.Include.NON_NULL) Boolean producerHistoryEnabled) {}
	/**
	 * Returns selected history buckets along with the state of collection.
	 */
	record Result(boolean enabled, String collectionState, InfrastructureResource resource, List<Point> buckets) {}
	/**
	 * Combines the resource measurements and activity reported for a time bucket.
	 */
	record Point(long fromMs, long toMs, Map<Metric, ResourceHistoryStore.Value> metrics,
			@JsonInclude(JsonInclude.Include.NON_NULL) ResourceHistoryStore.WorkerPoint worker) {}
}
