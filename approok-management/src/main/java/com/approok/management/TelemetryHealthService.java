package com.approok.management;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.TelemetryNodeHealth;
import com.approok.core.telemetry.WiTelemetryPool;

/** Periodic diagnostics independent of producer queues and disk-backed collection. */
final class TelemetryHealthService implements AutoCloseable {
	private final AppRookApplication app;
	private final ClusterInspection cluster;
	private final TelemetryConfig.Health policy;
	private final Effective configuration;
	private final TrafficTrendService trends;
	private final GatewayUniqueIpService gatewayIp;
	private final ResourceHistoryService resources;
	private final PerformanceHistoryService performance;
	private final InfrastructureHistoryService infrastructure;
	private final Supplier<WiTelemetryCollectorService> collector;
	private final AtomicBoolean polling = new AtomicBoolean();
	private volatile Inventory inventory = new Inventory("starting", null, 0, List.of());
	private volatile boolean closed;
	private long timer = -1;

	TelemetryHealthService(AppRookApplication app, TelemetryRetention retention, TrafficTrendService trends, GatewayUniqueIpService gatewayIp,
			ResourceHistoryService resources, PerformanceHistoryService performance, InfrastructureHistoryService infrastructure,
			Supplier<WiTelemetryCollectorService> collector) {
		this.app = app;
		this.cluster = new ClusterInspection(app);
		this.policy = TelemetryConfig.effectiveHealth(app.getAppRookConfig().getTelemetryConfig());
		this.trends = trends;
		this.gatewayIp = gatewayIp;
		this.resources = resources;
		this.performance = performance;
		this.infrastructure = infrastructure;
		this.collector = collector;
		var trend = trends == null ? null : trends.config();
		var ip = gatewayIp == null ? null : gatewayIp.config();
		configuration = new Effective(TelemetryConfig.VERSION, policy,
				new Events(retention.retentionMs(), retention.maxRecords(), retention.hasByteLimit() ? retention.maxBytes() : null,
						Math.min(ControllerTelemetry.DEFAULT_LATEST, retention.maxRecords()), Math.min(ControllerTelemetry.MAX_LATEST, retention.maxRecords())),
				trend == null ? null : new Trends(trend.pollIntervalMs(), trend.allowedLatenessSeconds(), trend.maxDiskBytes(),
						trend.maxQueryBuckets(), TrafficTrendStore.MAX_QUERY_POINTS,
						trend.tiers().stream().map(tier -> new Tier(tier.resolutionSeconds(), tier.retentionSeconds(), tier.maxBytes())).toList()),
				ip == null ? null : new GatewayIp(ip.dailyEnabled(), ip.monthlyEnabled(), ip.timeZone(), ip.precision(), ip.dailyRetention(),
						ip.monthlyRetention(), ip.maxGatewayBytes(), ip.maxDiskBytes(), ip.pollIntervalMs()),
				resources == null ? null : resources.settings(), performance == null ? null : performance.settings(),
				infrastructure == null ? null : infrastructure.settings());
	}

	synchronized void start() {
		if (!closed && timer < 0) timer = app.periodic(ignored -> poll(), 100, policy.pollIntervalMs());
	}

	private void poll() {
		if (closed || !polling.compareAndSet(false, true)) return;
		try {
			var members = cluster.members();
			var selected = members.stream().sorted(Comparator.comparing(node -> !app.id().equals(node.id())))
					.limit(policy.maxNodes()).toList();
			ClusterInspection.gather(selected.stream().map(this::probe).toList()).whenComplete((observations, failure) -> {
				try {
					if (!closed) update(observations, members.size() - selected.size(), failure);
				} finally { polling.set(false); }
			});
		} catch (RuntimeException failure) {
			update(null, 0, failure);
			polling.set(false);
		}
	}

	private java.util.concurrent.CompletableFuture<Observation> probe(ClusterNode node) {
		long started = System.nanoTime();
		return cluster.request(node, TelemetryNodeHealth.topic(node.id()), new JsonObject(), body -> decode(node.id(), body))
				.handle((health, failure) -> new Observation(node.id(), safeName(node), health,
						failure == null ? null : ClusterInspection.failureStatus(failure), System.currentTimeMillis(),
						java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)));
	}

	private static String safeName(ClusterNode node) {
		String name = node.name();
		return name != null && name.matches("[\\p{L}\\p{N} _.-]{1,128}") ? name : node.id();
	}

	private static TelemetryNodeHealth decode(String nodeId, Buffer body) {
		if (body == null || body.length() > TelemetryNodeHealth.MAX_BYTES) throw new IllegalArgumentException("Invalid telemetry report size");
		var health = Json.decodeValue(body, TelemetryNodeHealth.class);
		if (health == null || !nodeId.equals(health.nodeId()) || health.sampledAt() <= 0 || health.configuration() == null) {
			throw new IllegalArgumentException("Invalid node telemetry report");
		}
		return health;
	}

	private void update(List<Observation> observations, int omitted, Throwable failure) {
		long now = System.currentTimeMillis();
		var previous = inventory;
		if (failure != null) {
			inventory = new Inventory("poll_error", now, previous.omittedNodes(), previous.nodes());
			return;
		}
		var old = new HashMap<String, Tracked>();
		previous.nodes().forEach(node -> old.put(node.nodeId(), node));
		var current = new ArrayList<Tracked>();
		for (var item : observations) {
			var remembered = old.remove(item.nodeId());
			boolean received = item.sample() != null;
			current.add(new Tracked(item.nodeId(), item.name(), true, item.checkedAt(), item.latencyMs(), item.failure(),
					received ? item.checkedAt() : remembered == null ? null : remembered.seenAt(),
					received ? item.sample() : remembered == null ? null : remembered.sample()));
		}
		int unused = policy.maxNodes() - current.size();
		old.values().stream().filter(node -> node.seenAt() != null && now - node.seenAt() <= 4L * policy.staleAfterMs())
				.sorted(Comparator.comparing(Tracked::seenAt).reversed()).limit(unused)
				.map(node -> new Tracked(node.nodeId(), node.name(), false, node.checkedAt(), node.latencyMs(), "departed", node.seenAt(), node.sample()))
				.forEach(current::add);
		boolean partial = omitted > 0 || observations.stream().anyMatch(item -> item.failure() != null);
		inventory = new Inventory(partial ? "partial" : "ok", now, omitted, List.copyOf(current));
	}

	Snapshot snapshot() {
		long now = System.currentTimeMillis();
		var latest = inventory;
		var currentCollector = collector.get();
		return new Snapshot(now, configuration, currentCollector == null ? null : currentCollector.health(),
				trends == null ? null : trends.health(), gatewayIp == null ? null : gatewayIp.health(), resources == null ? null : resources.health(),
				performance == null ? null : performance.health(), infrastructure == null ? null : infrastructure.health(), latest.state(), latest.checkedAt(),
				latest.omittedNodes(), latest.nodes().stream().map(node -> view(node, now)).toList());
	}

	private Node view(Tracked node, long now) {
		Long age = node.seenAt() == null ? null : Math.max(0, now - node.seenAt());
		String state = age == null ? "unobserved" : !node.member() || age > policy.staleAfterMs() ? "stale"
				: node.failure() != null ? "partial" : "ok";
		var sample = node.sample();
		return new Node(node.nodeId(), node.name(), state, node.failure(), node.seenAt(), age, node.checkedAt(), node.latencyMs(),
				sample == null ? null : sample.sampledAt(), "ok".equals(state) ? sample.configuration() : null,
				sample == null ? null : sample.producer());
	}

	@Override public synchronized void close() {
		closed = true;
		if (timer >= 0) app.cancel(timer);
	}

	/**
	 * Holds a fresh telemetry probe result or failure for a node.
	 */
	private record Observation(String nodeId, String name, TelemetryNodeHealth sample, String failure, long checkedAt, long latencyMs) {}
	/**
	 * Keeps a current or departed node's last known telemetry state for display.
	 */
	private record Tracked(String nodeId, String name, boolean member, long checkedAt, long latencyMs, String failure, Long seenAt, TelemetryNodeHealth sample) {}
	/**
	 * Tracks the coverage and node results of the latest telemetry collection.
	 */
	private record Inventory(String state, Long checkedAt, int omittedNodes, List<Tracked> nodes) {}
	/**
	 * Combines collector and peer telemetry health for the Management response.
	 */
	record Snapshot(long observedAt, Effective configuration, WiTelemetryCollectorService.Health collector, TrafficTrendService.Health trends,
			GatewayUniqueIpService.Health gatewayIp, ResourceHistoryService.Health resourceHistory, PerformanceHistoryService.Health performance,
			InfrastructureHistoryService.Health infrastructureHistory, String nodeCollectionState,
			Long nodesCheckedAt, int omittedNodes, List<Node> nodes) {}
	/**
	 * Reports a node's latest telemetry status and the age of the last reading.
	 */
	record Node(String nodeId, String name, String state, String failure, Long lastSeenAt, Long ageMs, long checkedAt, long latencyMs,
			Long sampledAt, TelemetryNodeHealth.Configuration configuration, WiTelemetryPool.State producer) {}
	/**
	 * Summarizes the effective telemetry settings applied by Management.
	 */
	record Effective(int schemaVersion, TelemetryConfig.Health health, Events events, Trends trends, GatewayIp gatewayIp,
			ResourceHistoryService.Settings resourceHistory, PerformanceHistoryService.Settings performance,
			InfrastructureHistoryService.Settings infrastructureHistory) {}
	/**
	 * Reports retained-event limits and the limits for querying recent events.
	 */
	record Events(long retentionMs, int maxRecords, Long maxBytes, int latestDefaultLimit, int latestMaxLimit) {}
	/**
	 * Reports traffic trend limits, accepted lateness, and retained resolutions.
	 */
	record Trends(int pollIntervalMs, int allowedLatenessSeconds, long maxDiskBytes, int maxQueryBuckets, int maxQueryPoints, List<Tier> tiers) {}
	/**
	 * Describes a retained telemetry resolution and its duration and byte limits.
	 */
	record Tier(int resolutionSeconds, long retentionSeconds, long maxBytes) {}
	/**
	 * Reports the effective settings for gateway source-address estimates.
	 */
	record GatewayIp(boolean dailyEnabled, boolean monthlyEnabled, String timeZone, int precision, int dailyRetention, int monthlyRetention,
			int maxGatewayBytes, int maxDiskBytes, int pollIntervalMs) {}
}
