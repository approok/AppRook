package com.approok.management;

import static com.approok.core.traffic.PerformanceTrendCounters.BIN_COUNT;
import static com.approok.core.traffic.PerformanceTrendCounters.COVERAGE;
import static com.approok.core.traffic.PerformanceTrendCounters.ERRORS;
import static com.approok.core.traffic.PerformanceTrendCounters.OBSERVATIONS;
import static com.approok.core.traffic.PerformanceTrendCounters.UPPER_BOUNDS_MS;
import static com.approok.core.traffic.ResourcePerformanceCounters.ABORTED;
import static com.approok.core.traffic.ResourcePerformanceCounters.MAX_OPERATIONS_PER_BUCKET;
import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.HistoryIdentity;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.PerformanceTrendCounters.Settings;
import com.approok.core.traffic.ResourcePerformanceCounters;
import com.approok.core.traffic.ResourcePerformanceCounters.Identity;
import com.approok.core.traffic.TrafficDiagnostics;
import com.approok.core.traffic.TrafficTrendCounters.Bucket;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Range;
import com.approok.core.traffic.TrafficTrendCounters.Report;
import com.approok.core.traffic.TrafficTrendCounters.Series;

/** Stores resource histograms independently of the legacy protocol totals. */
final class ResourcePerformanceHistory implements AutoCloseable {
	static final int PEERS_PER_POLL = 8;
	private static final int MAX_TRACKED_PEERS = 256;
	private static final Pattern NODE_ID = Pattern.compile("[a-zA-Z0-9_-]{1,128}");
	private static final Pattern LISTENER_ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");
	private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

	private final AppRookApplication app;
	private final ClusterInspection cluster;
	private final PerformanceHistoryConfig.Resources policy;
	private final TrendConfig storage;
	private final TrafficTrendStore store;
	private final int pending;
	private final long width;
	private final AtomicBoolean polling = new AtomicBoolean();
	private final PeerRotation rotation = new PeerRotation();
	private volatile CollectionStatus collection = new CollectionStatus("warming_up", Map.of());
	private volatile boolean closed;
	private long timer = -1;

	ResourcePerformanceHistory(AppRookApplication app, PerformanceHistoryConfig config) throws IOException {
		this.app = app;
		cluster = new ClusterInspection(app);
		policy = config.resources();
		var base = config.storage();
		Path directory = Path.of(base.directory()).resolve("resource-performance-v1");
		storage = new TrendConfig(true, directory.toString(), policy.maxDiskBytes(), base.allowedLatenessSeconds(),
				base.pollIntervalMs(), base.maxQueryBuckets(), base.tiers());
		pending = config.maxPendingBuckets();
		width = storage.tiers().getFirst().widthMs();
		String clusterName = app.getClusterConfig() == null ? app.name() : app.getClusterConfig().getClusterName();
		store = new TrafficTrendStore(storage, clusterName + "/resource-performance-v1", policy.maxSeries());
	}

	synchronized void start() {
		if (!closed && timer < 0) timer = app.periodic(ignored -> poll(), storage.pollIntervalMs(), storage.pollIntervalMs());
	}

	Capabilities capabilities() {
		return new Capabilities(true, new Limits(policy.httpEnabled(), policy.eventBusEnabled(), storage.tiers(),
				storage.maxQueryBuckets(), TrafficTrendStore.MAX_QUERY_POINTS, UPPER_BOUNDS_MS, policy.maxResourcesPerNode(),
				policy.maxSeries(), policy.maxDiskBytes(), pending, storage.pollIntervalMs(), storage.allowedLatenessSeconds()));
	}

	private void poll() {
		if (closed || !polling.compareAndSet(false, true)) return;
		try {
			long now = System.currentTimeMillis();
			long to = bucketStart(now, width);
			long from = Math.max(bucketStart(now - storage.allowedLatenessSeconds() * 1000L, width), to - pending * width);
			if (from >= to) { polling.set(false); return; }
			var members = cluster.members();
			var selection = rotation.next(members);
			var active = new HashSet<String>();
			members.forEach(node -> active.add(node.id()));
			app.runOnWorker(ignored -> collect(selection, active, from, to));
		} catch (RuntimeException error) { failPoll(); }
	}

	private void collect(List<ClusterNode> selection, Set<String> active, long from, long to) {
		if (closed) { polling.set(false); return; }
		try {
			var writer = new PollWriter();
			ClusterInspection.gather(selection.stream().map(node -> fetch(writer, node, from, to)).toList())
					.whenComplete((peers, failure) -> {
						if (closed) { polling.set(false); return; }
						if (failure == null) finishPoll(writer, peers, active);
						else failPoll();
					});
		} catch (IOException failure) {
			diskError();
			polling.set(false);
		} catch (RuntimeException unavailable) { failPoll(); }
	}

	private CompletableFuture<PeerStatus> fetch(PollWriter writer, ClusterNode node, long from, long to) {
		long pageMs = width * ResourcePerformanceCounters.MAX_REPORT_BUCKETS;
		String identity = WorkloadIdentity.node(node, app.cluster() == null);
		CompletableFuture<NodeStatus> fetched = CompletableFuture.completedFuture(null);
		for (long start = from; start < to; start += pageMs) {
			var range = new Range(start, Math.min(to, start + pageMs));
			var body = new JsonObject().put("fromMs", range.fromMs()).put("toMs", range.toMs());
			fetched = fetched.thenCompose(previous -> {
				if (closed || previous != null && (previous.incomplete() || !previous.settings().httpEnabled() && !previous.settings().eventBusEnabled()))
					return CompletableFuture.completedFuture(previous);
				var response = cluster.request(node, ResourcePerformanceCounters.topic(node.id()), body, ResourcePerformanceHistory::copyReport);
				return decodeOnWorker(node.id(), range, response).handle((page, error) -> {
					if (error != null || closed) {
						return previous == null ? new NodeStatus(new Settings(false, false), Map.of(), false, true)
								: new NodeStatus(previous.settings(), Map.of(), previous.truncated(), true);
					}
					writer.accept(node.id(), identity, page);
					var resources = new HashMap<String, ResourceStatus>();
					for (var resource : page.resources())
						resources.put(resource.id(), new ResourceStatus(resource.historyKey(), resource.active()));
					return new NodeStatus(page.settings(), Map.copyOf(resources), page.truncated() || previous != null && previous.truncated(), false);
				});
			});
		}
		return fetched.thenApply(status -> new PeerStatus(node.id(), status));
	}

	static byte[] copyReport(Buffer message) {
		if (message == null || message.length() > TrafficDiagnostics.MAX_REPORT_BYTES)
			throw new IllegalArgumentException("Resource performance report exceeds its limit");
		return message.getBytes();
	}

	CompletableFuture<ResourcePerformanceCounters.Report> decodeOnWorker(String node, Range range, CompletableFuture<byte[]> response) {
		return response.thenApplyAsync(bytes -> decode(node, range, bytes), app.getWorkerEventLoopGroup());
	}

	private ResourcePerformanceCounters.Report decode(String node, Range range, byte[] bytes) {
		var report = Json.decodeValue(new String(bytes, StandardCharsets.UTF_8), ResourcePerformanceCounters.Report.class);
		if (report == null || !node.equals(report.nodeId()) || report.settings() == null || report.resources() == null
				|| report.resources().size() > PerformanceHistoryConfig.Resources.MAX_RESOURCES) invalid();
		boolean enabled = report.settings().httpEnabled() || report.settings().eventBusEnabled();
		if (!enabled) {
			if (!report.resources().isEmpty()) invalid();
			return report;
		}
		if (report.resolutionSeconds() == null || report.resolutionSeconds() * 1000L != width) invalid();
		var seen = new HashSet<String>();
		for (var resource : report.resources()) {
			if (resource == null || resource.protocol() == null || !report.settings().enabled(resource.protocol())
					|| !matches(resource.protocol() == Protocol.HTTP ? LISTENER_ID : HASH, resource.id())
					|| resource.historyKey() != null && (resource.protocol() != Protocol.HTTP || !matches(HASH, resource.historyKey()))
					|| resource.buckets() == null || resource.buckets().size() > ResourcePerformanceCounters.MAX_REPORT_BUCKETS
					|| !seen.add(resource.id())) invalid();
			var starts = new HashSet<Long>();
			for (var bucket : resource.buckets()) {
				if (bucket == null || bucket.startMs() < range.fromMs() || bucket.startMs() >= range.toMs()
						|| bucket.startMs() % width != 0 || !starts.add(bucket.startMs()) || bucket.revision() < 0
						|| bucket.coveredMs() < 1 || bucket.coveredMs() > width || bucket.coveredMs() < width && !bucket.partial()
						|| bucket.observations() < 0 || bucket.observations() > MAX_OPERATIONS_PER_BUCKET
						|| bucket.errors() < 0 || bucket.errors() > bucket.observations() || bucket.aborted() < 0
						|| bucket.aborted() > MAX_OPERATIONS_PER_BUCKET || resource.protocol() != Protocol.HTTP && bucket.aborted() != 0
						|| bucket.histogram() == null || bucket.histogram().length != (bucket.observations() == 0 ? 0 : BIN_COUNT)) invalid();
				Long last = bucket.lastObservedAt();
				if (bucket.observations() == 0 ? last != null : last == null || last < bucket.startMs() || last >= bucket.startMs() + width) invalid();
				long measured = 0;
				for (long count : bucket.histogram()) {
					if (count < 0 || count > bucket.observations() - measured) invalid();
					measured += count;
				}
			}
		}
		return report;
	}

	private void finishPoll(PollWriter writer, List<PeerStatus> peers, Set<String> active) {
		try {
			var seen = new LinkedHashMap<String, NodeStatus>();
			previousPeers(seen, active, peers);
			boolean incomplete = active.size() > peers.size();
			for (var peer : peers) {
				var status = peer.status();
				incomplete |= status == null || status.incomplete() || status.truncated();
				if (status != null) seen.put(peer.nodeId(), status);
			}
			while (seen.size() > MAX_TRACKED_PEERS) seen.pollFirstEntry();
			if (writer.diskFailed) diskError();
			collection = new CollectionStatus(writer.diskFailed ? "disk_error" : writer.limited ? "budget_rejected" : incomplete ? "partial" : "ok",
					java.util.Collections.unmodifiableMap(seen));
		} finally { polling.set(false); }
	}

	private void previousPeers(Map<String, NodeStatus> seen, Set<String> active, List<PeerStatus> peers) {
		var refreshed = new HashSet<String>();
		peers.forEach(peer -> refreshed.add(peer.nodeId()));
		collection.nodes().forEach((id, status) -> {
			if (active.contains(id) && !refreshed.contains(id)) seen.put(id, status);
		});
	}

	private void diskError() {
		if (!"disk_error".equals(collection.state())) app.logger().warn("Resource performance history write failed");
		collection = new CollectionStatus("disk_error", collection.nodes());
	}

	/**
	 * Applies one polling cycle's resource performance updates to history.
	 */
	private final class PollWriter {
		private final Set<String> admitted = new HashSet<>();
		private volatile boolean diskFailed;
		private volatile boolean limited;

		PollWriter() throws IOException {
			store.maintain(System.currentTimeMillis());
			admitted.addAll(store.retainedSources(Protocol.HTTP.metric()));
			admitted.addAll(store.retainedSources(Protocol.EVENTBUS.metric()));
		}

		synchronized void accept(String nodeId, String nodeHistoryKey, ResourcePerformanceCounters.Report page) {
			if (closed || diskFailed) return;
			var onDisk = new ArrayList<Report>();
			try {
				for (var resource : page.resources()) {
					if (!enabled(resource.protocol()) || resource.buckets().isEmpty()) continue;
					String id = sourceId(nodeId, resource.protocol(), resource.id());
					if (!admitted.contains(id) && admitted.size() >= policy.maxSeries()) {
						limited = true;
						continue;
					}
					admitted.add(id);
					onDisk.add(toStore(id, nodeId, nodeHistoryKey, resource));
				}
				limited |= store.ingest(onDisk, System.currentTimeMillis());
			} catch (IOException | RuntimeException failure) {
				diskFailed = true;
			}
		}
	}

	private Report toStore(String streamId, String nodeId, String nodeHistoryKey, ResourcePerformanceCounters.Resource resource) {
		var identity = new Identity(nodeId, nodeHistoryKey, resource.id(), resource.historyKey());
		var metric = resource.protocol().metric();
		var buckets = resource.buckets().stream().map(sample -> {
			var counts = new ArrayList<Count>();
			counts.add(new Count(new Series(metric, null, null, null, COVERAGE, identity), sample.coveredMs()));
			add(counts, resource.protocol(), OBSERVATIONS, sample.observations(), sample.lastObservedAt());
			add(counts, resource.protocol(), ERRORS, sample.errors(), null);
			add(counts, resource.protocol(), ABORTED, sample.aborted(), null);
			for (int bin = 0; bin < sample.histogram().length; bin++) add(counts, resource.protocol(), bin, sample.histogram()[bin], null);
			return new Bucket(sample.startMs(), sample.revision(), sample.coveredMs(), sample.partial(), counts);
		}).toList();
		return new Report(streamId, (int) (width / 1000), buckets);
	}

	private static void add(List<Count> counts, Protocol protocol, int component, long amount, Long last) {
		if (amount != 0) counts.add(new Count(new Series(protocol.metric(), null, null, null, component), amount, last));
	}

	Result query(Protocol protocol, String node, String listener, String historyKey, String topic,
			long from, long to, int resolution) throws IOException {
		if (!matches(NODE_ID, node) || (protocol == Protocol.HTTP
				? !matches(LISTENER_ID, listener) || topic != null || historyKey != null && !matches(HASH, historyKey)
				: listener != null || historyKey != null || !ResourcePerformanceCounters.validTopic(topic))) invalid();
		var status = collection;
		boolean enabled = enabled(protocol);
		if (!enabled) return new Result(false, protocol, node, listener, historyKey, topic, "disabled", status.state(), false, List.of());

		String resourceId = protocol == Protocol.HTTP ? listener : ResourcePerformanceCounters.topicKey(topic);
		var current = status.nodes().get(node);
		var known = current == null ? null : current.resources().get(resourceId);
		String exact = sourceId(node, protocol, resourceId);
		String stableNode = null;
		if (historyKey != null) {
			if (known != null) {
				if (!historyKey.equals(known.historyKey())) invalid();
				stableNode = stableNodeKey(node);
			} else {
				var saved = store.retainedResource(exact, protocol.metric());
				if (saved != null && node.equals(saved.sourceNodeId()) && resourceId.equals(saved.resourceId())) {
					if (!historyKey.equals(saved.historyKey())) invalid();
					stableNode = stableNodeKey(node);
				}
			}
		}
		String selectedNodeHistory = stableNode;
		var retained = store.queryRows(from, to, resolution, stableNode == null ? exact : null,
				stableNode == null ? null : row -> row.counts().stream().anyMatch(count -> {
					var resource = count.series().resource();
					return count.series().metric() == protocol.metric() && resource != null
							&& historyKey.equals(resource.historyKey()) && (row.nodeId().equals(exact) || selectedNodeHistory.equals(resource.nodeHistoryKey()));
				}), null, System.currentTimeMillis());
		var visibleIds = new HashSet<String>();
		visibleIds.add(exact);
		retained.buckets().forEach(bucket -> bucket.sources().forEach(row -> visibleIds.add(row.nodeId())));
		var impacts = retained.impacts().stream().filter(impact -> visibleIds.contains(impact.nodeId())).toList();
		var points = retained.buckets().stream().map(point -> PerformanceHistoryService.summarize(point, 1, impacts, true)).toList();
		boolean recorded = points.stream().anyMatch(point -> point.observedSources() > 0);
		String sourceState = known != null && known.active() ? "enabled"
				: recorded ? "historical" : current == null || current.incomplete() || current.truncated() ? "unobserved"
				: current.settings().enabled(protocol) ? "unknown" : "disabled";
		return new Result(true, protocol, node, listener, historyKey, topic, sourceState, status.state(),
				retained.impactTrackingLimited(), points);
	}

	private String stableNodeKey(String nodeId) {
		var node = cluster.member(nodeId);
		if (node == null) return null;
		boolean standalone = app.cluster() == null;
		String key = WorkloadIdentity.node(node, standalone);
		if (key == null) return null;
		return cluster.members().stream().filter(member -> key.equals(WorkloadIdentity.node(member, standalone))).limit(2).count() == 1 ? key : null;
	}

	private boolean enabled(Protocol protocol) { return protocol == Protocol.HTTP ? policy.httpEnabled() : policy.eventBusEnabled(); }
	private static String sourceId(String node, Protocol protocol, String resource) { return HistoryIdentity.hash("resource-performance", node, protocol.name(), resource); }
	private static boolean matches(Pattern pattern, String value) { return value != null && pattern.matcher(value).matches(); }
	private static void invalid() { throw new IllegalArgumentException("Invalid resource performance selection or report"); }

	private void failPoll() {
		collection = new CollectionStatus("poll_error", Map.of());
		polling.set(false);
	}

	@Override public synchronized void close() {
		if (closed) return;
		closed = true;
		if (timer >= 0) app.cancel(timer);
		try { store.close(); } catch (IOException failure) { app.logger().warn("Could not close resource performance history"); }
	}

	/**
	 * Rotates through the peer list so bounded polls can cover different nodes.
	 */
	static final class PeerRotation {
		private int offset;

		<T> List<T> next(List<T> members) {
			int count = Math.min(PEERS_PER_POLL, members.size());
			var selected = new ArrayList<T>(count);
			for (int i = 0; i < count; i++) selected.add(members.get((offset + i) % members.size()));
			offset = members.isEmpty() ? 0 : (offset + count) % members.size();
			return selected;
		}
	}

	/**
	 * Associates a polling outcome with its reporting peer.
	 */
	private record PeerStatus(String nodeId, NodeStatus status) {}
	/**
	 * Tracks a resource's stable history key and active state.
	 */
	private record ResourceStatus(String historyKey, boolean active) {}
	/**
	 * Records the resource collection settings, observed resources, and completeness for one node.
	 */
	private record NodeStatus(Settings settings, Map<String, ResourceStatus> resources, boolean truncated, boolean incomplete) {}
	/**
	 * Holds the latest collection state for all polled nodes.
	 */
	private record CollectionStatus(String state, Map<String, NodeStatus> nodes) {}
	/**
	 * Reports whether per-resource performance history is enabled and how it can be queried.
	 */
	record Capabilities(boolean enabled, Limits settings) {}
	/**
	 * Summarizes enabled protocols, resolutions, and query limits.
	 */
	record Limits(boolean httpEnabled, boolean eventBusEnabled, List<TrendConfig.Tier> tiers, int maxQueryBuckets, int maxQueryPoints,
			List<Integer> latencyUpperBoundsMs, int maxResourcesPerNode, int maxSeries, long maxDiskBytes, int maxPendingBuckets,
			int pollIntervalMs, int allowedLatenessSeconds) {}
	/**
	 * Returns history and collection information for a particular listener or event bus topic.
	 */
	record Result(boolean enabled, Protocol protocol, String sourceNodeId, String listenerId, String historyKey, String topic,
			String sourceState, String collectionState, boolean impactTrackingLimited, List<PerformanceHistoryService.Point> buckets) {}
}
