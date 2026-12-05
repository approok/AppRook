package com.approok.management;

import java.io.IOException;
import java.time.Clock;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.GatewayUniqueIpConfig;
import com.approok.core.traffic.DenseHyperLogLog;
import com.approok.core.traffic.GatewaySourceHistory;
import com.approok.core.traffic.GatewaySourceHistory.Grain;
import com.approok.core.traffic.GatewaySourceHistory.Period;
import com.approok.core.traffic.GatewaySourceHistory.Report;
import com.approok.core.type.NodeType;

/** Polls Gateway sketches and exposes only estimates derived from committed data. */
final class GatewayUniqueIpService implements AutoCloseable {
	private static final int MAX_GATEWAYS_PER_POLL = 64;
	private final AppRookApplication app;
	private final GatewayUniqueIpConfig config;
	private final Clock clock;
	private final ClusterInspection cluster;
	private final GatewayUniqueIpStore store;
	private final AtomicBoolean polling = new AtomicBoolean();
	private volatile Poll status = new Poll("warming_up", 0, List.of());
	private volatile Long lastSuccessfulAt;
	private volatile Long lastPollAt;
	private volatile long budgetEpisodes;
	private volatile long diskErrorEpisodes;
	private volatile boolean closed;
	private int nextGateway;
	private long timer = -1;

	GatewayUniqueIpService(AppRookApplication app, GatewayUniqueIpConfig config) throws IOException {
		this.app = app;
		this.config = config;
		clock = app.telemetryCalendarClock();
		cluster = new ClusterInspection(app);
		var clusterConfig = app.getClusterConfig();
		store = new GatewayUniqueIpStore(config, clusterConfig == null ? app.name() : clusterConfig.getClusterName());
	}

	synchronized void start() {
		if (!closed && timer < 0) timer = app.periodic(ignored -> poll(), config.pollIntervalMs(), config.pollIntervalMs());
	}

	private void poll() {
		if (closed || !polling.compareAndSet(false, true)) return;
		try {
			var gateways = cluster.members().stream().filter(node -> node.nodeType() == NodeType.GatewayApp).toList();
			int size = gateways.size();
			int count = Math.min(size, MAX_GATEWAYS_PER_POLL);
			int first = nextGateway;
			var selected = IntStream.range(0, count).mapToObj(i -> gateways.get((first + i) % size)).toList();
			nextGateway = size == 0 ? 0 : (nextGateway + count) % size;
			ClusterInspection.gather(selected.stream().map(node -> cluster.request(node, GatewaySourceHistory.topic(node.id()),
					new JsonObject(), payload -> decode(node.id(), payload)).handle((report, error) ->
							new Observation(node.id(), report))).toList()).whenComplete((observations, failure) -> {
				if (closed) { polling.set(false); return; }
				try { app.runOnWorker(ignored -> persist(observations, size, failure)); }
				catch (RuntimeException rejected) { failPoll(); }
			});
		} catch (RuntimeException failure) { failPoll(); }
	}

	private void persist(List<Observation> observations, int expected, Throwable failure) {
		if (closed) { polling.set(false); return; }
		if (failure != null) { failPoll(); return; }
		long now = System.currentTimeMillis();
		lastPollAt = now;
		var sources = observations.stream().map(item -> {
			var report = item.report();
			return report == null ? new Source(item.nodeId(), null, false, false, false)
					: new Source(item.nodeId(), report.gatewayId(), true, report.dailyEnabled(), report.monthlyEnabled());
		}).toList();
		try {
			var ready = observations.stream().map(Observation::report).filter(Objects::nonNull).toList();
			store.ingest(ready, clock.millis());
			if (ready.stream().anyMatch(report -> !report.entries().isEmpty())) lastSuccessfulAt = now;
			status = new Poll(expected == ready.size() ? "ok" : "partial", expected, sources);
		} catch (GatewayUniqueIpStore.BudgetExceeded limited) {
			if (!"budget_rejected".equals(status.state())) budgetEpisodes++;
			status = new Poll("budget_rejected", expected, sources);
		} catch (IOException | RuntimeException failed) {
			if (!"disk_error".equals(status.state())) {
				diskErrorEpisodes++;
				app.logger().warn("Gateway unique IP checkpoint write failed");
			}
			status = new Poll("disk_error", expected, sources);
		} finally { polling.set(false); }
	}

	private void failPoll() {
		lastPollAt = System.currentTimeMillis();
		status = new Poll("poll_error", 0, List.of());
		polling.set(false);
	}

	private static Report decode(String nodeId, Buffer payload) {
		if (payload == null || payload.length() > GatewaySourceHistory.MAX_REPORT_BYTES) {
			throw new IllegalArgumentException("Invalid Gateway unique IP report size");
		}
		var report = Json.decodeValue(payload, Report.class);
		if (!GatewayUniqueIpStore.validReport(report, nodeId)) throw new IllegalArgumentException("Invalid Gateway unique IP report");
		return report;
	}

	Result query(Grain grain, String id, String gatewayId) {
		if (gatewayId != null && !GatewayUniqueIpConfig.validId(gatewayId)) throw new IllegalArgumentException("Invalid gatewayId");
		long now = clock.millis();
		var period = Period.parse(grain, id, config.zone());
		if (period.toMs() <= period.fromMs() || period.fromMs() > now) throw new IllegalArgumentException("Invalid or future calendar period");
		Poll latest = status;
		if (!grain.enabled(config)) return result(period, gatewayId, "disabled", latest.state(), null, 0, 0);
		if (period.fromMs() < Period.containing(grain, now, config.zone(), grain.retention(config) - 1).fromMs()) {
			return result(period, gatewayId, "expired", latest.state(), null, 0, 0);
		}
		return summarize(config, period, gatewayId, store.forPeriod(period, gatewayId), latest, now);
	}

	static Result summarize(GatewayUniqueIpConfig config, Period period, String gatewayId, List<GatewayUniqueIpStore.Row> rows,
			Poll latest, long now) {
		boolean open = period.toMs() > now;
		long coveredThrough = Math.min(period.toMs(), now);
		long requiredThrough = open ? Math.max(period.fromMs(), now - 2L * config.pollIntervalMs()) : period.toMs();
		var byGateway = rows.stream().collect(Collectors.groupingBy(GatewayUniqueIpStore.Row::gatewayId));
		var byNode = new HashMap<String, String>();
		rows.forEach(row -> byNode.put(row.nodeId(), row.gatewayId()));
		boolean incomplete = "disk_error".equals(latest.state()) || "budget_rejected".equals(latest.state());
		var active = new HashSet<String>();
		for (var source : latest.sources()) {
			String id = source.gatewayId() == null ? byNode.getOrDefault(source.nodeId(), source.nodeId()) : source.gatewayId();
			if (gatewayId != null && !gatewayId.equals(id)) continue;
			boolean observed = byGateway.containsKey(id);
			boolean unreported = !source.available() || !source.enabled(period.grain());
			if (open || (!observed && unreported)) {
				if (!active.add(id) || unreported || !observed) incomplete = true;
			}
		}
		int unpolled = gatewayId == null ? Math.max(0, latest.expected() - latest.sources().size()) : 0;
		if ((open && !active.containsAll(byGateway.keySet())) || unpolled > 0) incomplete = true;
		active.addAll(byGateway.keySet());
		int expected = active.size() + unpolled;
		if (rows.isEmpty()) return result(period, gatewayId, "missing", latest.state(), null, 0, expected);
		var profile = rows.getFirst().entry().profile();
		if (profile.precision() != config.precision() || !profile.timeZone().equals(config.timeZone())
				|| rows.stream().map(GatewayUniqueIpStore.Row::entry).anyMatch(row -> !row.period().equals(period) || !profile.equals(row.profile()))) {
			return result(period, gatewayId, "incompatible", latest.state(), null, byGateway.size(), expected);
		}
		var merged = new byte[1 << config.precision()];
		for (var group : byGateway.values()) {
			long end = period.fromMs();
			for (var row : group.stream().map(GatewayUniqueIpStore.Row::entry).sorted(Comparator.comparingLong(GatewaySourceHistory.Entry::coveredFromMs)).toList()) {
				if (row.coveredFromMs() > end || row.missingPeer()) incomplete = true;
				end = Math.max(end, row.coveredToMs());
				DenseHyperLogLog.merge(merged, row.registers());
			}
			if (end < requiredThrough || end > coveredThrough) incomplete = true;
		}
		return result(period, gatewayId, incomplete ? "partial" : "ok", latest.state(), DenseHyperLogLog.estimate(merged), byGateway.size(), expected);
	}

	private static Result result(Period period, String gatewayId, String state, String collection, Long estimate, int observed, int expected) {
		return new Result(gatewayId == null ? "cluster" : "gateway", period.grain(), period.id(), period.fromMs(), period.toMs(),
				true, estimate, state, collection, observed, expected);
	}

	String timeZone() { return config.timeZone(); }
	GatewayUniqueIpConfig config() { return config; }
	Health health() {
		var latest = status;
		return new Health(latest.state(), lastPollAt, lastSuccessfulAt, latest.expected(),
				latest.sources().stream().filter(Source::available).count(), budgetEpisodes, diskErrorEpisodes, store.health());
	}

	Configuration configuration() {
		var gateways = store.gatewayNodes();
		for (var source : status.sources()) {
			if (source.gatewayId() != null) gateways.put(source.gatewayId(), source.nodeId());
		}
		long now = clock.millis();
		return new Configuration(config.dailyEnabled(), config.monthlyEnabled(), timeZone(),
				Period.containing(Grain.DAILY, now, config.zone(), 0).id(), Period.containing(Grain.MONTHLY, now, config.zone(), 0).id(),
				gateways.entrySet().stream().map(entry -> new Gateway(entry.getKey(), entry.getValue()))
						.sorted(Comparator.comparing(Gateway::gatewayId)).toList());
	}

	@Override public synchronized void close() {
		if (closed) return;
		closed = true;
		if (timer >= 0) app.cancel(timer);
		try { store.close(); }
		catch (IOException failure) { app.logger().warn("Could not close Gateway unique IP checkpoint"); }
	}

	/**
	 * Associates a gateway history report with the responding node.
	 */
	private record Observation(String nodeId, Report report) {}
	/**
	 * Describes one gateway and the source-address periods it reports.
	 */
	record Source(String nodeId, String gatewayId, boolean available, boolean dailyEnabled, boolean monthlyEnabled) {
		boolean enabled(Grain grain) { return grain == Grain.DAILY ? dailyEnabled : monthlyEnabled; }
	}
	/**
	 * Records the expected gateways and the sources reached by a collection pass.
	 */
	record Poll(String state, int expected, List<Source> sources) {}
	/**
	 * Returns the estimate and coverage for a gateway or cluster calendar period.
	 */
	record Result(String scope, Grain grain, String period, long fromMs, long toMs, boolean approximate, Long estimate,
			String status, String collectionStatus, int observedGateways, int expectedGateways) {}
	/**
	 * Pairs the stable gateway identifier with its current node identifier.
	 */
	record Gateway(String gatewayId, String nodeId) {}
	/**
	 * Shows which calendar reports are enabled and which periods are current.
	 */
	record Configuration(boolean dailyEnabled, boolean monthlyEnabled, String timeZone, String today, String thisMonth,
			List<Gateway> gateways) {}
	/**
	 * Summarizes gateway collection progress and availability.
	 */
	record Health(String state, Long checkedAt, Long lastSuccessfulAt, int expectedGateways, long observedGateways,
			long budgetEpisodes, long diskErrorEpisodes, GatewayUniqueIpStore.Health storage) {}
}
