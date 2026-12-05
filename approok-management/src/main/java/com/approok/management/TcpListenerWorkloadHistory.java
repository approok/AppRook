package com.approok.management;

import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.approok.core.app.AppRookApplication;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.TrafficTrendCounters.Bucket;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Report;
import com.approok.core.traffic.TrafficTrendCounters.Series;
import com.approok.management.WorkloadHistoryService.Rate;

/** Retains a bounded view of the TCP diagnostics already sampled by Workload History. */
final class TcpListenerWorkloadHistory implements AutoCloseable {
	private static final int IDENTITY = -1;
	private static final int VALUE = 0, SAMPLES = 1, ELAPSED = 2, GAP = 3, FIELDS = 4;
	private static final long MAX_INTERVAL_MS = 60_000;

	private final AppRookApplication app;
	private final TrafficTrendStore store;
	private final int maxSeries;
	private final int pollMs;
	private final int fineSeconds;
	private final long fineMs;
	private final long latenessMs;
	private final int maxListenersPerNode;
	private final Map<String, Map<String, Counters>> baselines = new HashMap<>();
	private final Map<BucketKey, Interval> pending = new HashMap<>();
	private final Map<String, Long> sealed = new HashMap<>();
	private final Set<String> admitted;
	private final Map<String, String> listenerKeys = new HashMap<>();
	private volatile Map<String, String> knownKeys = Map.of();
	private boolean truncated;
	private boolean missed;
	private volatile String state = "waiting";

	TcpListenerWorkloadHistory(AppRookApplication app, ResourceHistoryConfig config, TrendConfig workload,
			String clusterName, int maxListenersPerNode) throws IOException {
		this.app = app;
		var policy = config.tcpListenerDetails();
		maxSeries = policy.maxSeries();
		pollMs = workload.pollIntervalMs();
		fineSeconds = workload.tiers().getFirst().resolutionSeconds();
		fineMs = fineSeconds * 1000L;
		latenessMs = workload.allowedLatenessSeconds() * 1000L;
		this.maxListenersPerNode = maxListenersPerNode;
		long disk = policy.maxDiskBytes();
		var tiers = new ArrayList<TrendConfig.Tier>();
		for (var tier : workload.tiers()) {
			tiers.add(new TrendConfig.Tier(tier.resolutionSeconds(), tier.retentionSeconds(), Math.min(tier.maxBytes(), disk / 3)));
		}
		var path = Path.of(config.directory()).resolve("tcp-listener-metrics-v1");
		var storage = new TrendConfig(true, path.toString(), disk, workload.allowedLatenessSeconds(), pollMs,
				workload.maxQueryBuckets(), tiers);
		store = new TrafficTrendStore(storage, clusterName + "/tcp-listener-metrics-v1", maxSeries);
		admitted = new HashSet<>(store.retainedSources(Metric.TCP));
	}

	String state() { return state; }

	void observe(String nodeId, String nodeIdentity, List<JsonObject> rows, long receivedAt) {
		var before = baselines.getOrDefault(nodeId, Map.of());
		var next = new HashMap<String, Counters>();
		var seen = new HashSet<String>();
		var measured = new HashSet<String>();
		int listeners = 0;
		boolean keysChanged = false;
		for (var row : rows) {
			String key = row.getString("id");
			if (key == null || !key.startsWith(nodeId + ":") || key.length() > 192 || !seen.add(key)) continue;
			var prior = before.get(key);
			boolean active = WorkloadHistoryService.alive(row);
			if (!active && prior == null) continue;
			var value = Counters.read(row);
			long start = value.at() == null ? -1 : bucketStart(value.at(), fineMs);
			if (start < 0 || value.at() > receivedAt + latenessMs || expired(start, receivedAt)
					|| start <= sealed.getOrDefault(key, -1L)) {
				missed = true;
				continue;
			}
			if (listeners == maxListenersPerNode || !admit(key)) {
				truncated = true;
				continue;
			}
			listeners++;
			measured.add(key);
			String historyKey = row.getString("historyKey");
			if (historyKey != null && !historyKey.equals(listenerKeys.put(key, historyKey))) keysChanged = true;
			if (prior != null) {
				long previousStart = bucketStart(prior.at(), fineMs);
				if (previousStart < start) {
					var previous = pending.get(new BucketKey(key, previousStart));
					if (previous != null) previous.advanced = true;
				}
			}
			var interval = pending.computeIfAbsent(new BucketKey(key, start), ignored -> new Interval(nodeIdentity, historyKey));
			interval.add(value, prior, receivedAt + (start + fineMs - value.at()) + pollMs);
			if (active) next.put(key, value);
		}
		before.forEach((key, prior) -> {
			if (!measured.contains(key)) markGap(key, prior);
		});
		if (next.isEmpty()) baselines.remove(nodeId);
		else baselines.put(nodeId, next);
		if (keysChanged) knownKeys = Map.copyOf(listenerKeys);
	}

	private boolean admit(String key) {
		return admitted.contains(key) || admitted.size() < maxSeries && admitted.add(key);
	}

	void gap(String nodeId) {
		var previous = baselines.remove(nodeId);
		if (previous != null) previous.forEach(this::markGap);
	}

	void failedSample(String nodeId) {
		gap(nodeId);
		state = "sample_error";
	}

	void prune(Set<String> active) {
		for (String nodeId : List.copyOf(baselines.keySet())) if (!active.contains(nodeId)) gap(nodeId);
	}

	private void markGap(String key, Counters prior) {
		long start = bucketStart(prior.at(), fineMs);
		if (start <= sealed.getOrDefault(key, -1L)) return;
		var interval = pending.get(new BucketKey(key, start));
		if (interval != null) interval.markGap();
	}

	/** Writes only closed source buckets. A quiet source has one poll of grace after its projected bucket end. */
	void flushClosed(long now) {
		try {
			store.maintain(now);
			var ready = new ArrayList<BucketKey>();
			var reports = new ArrayList<Report>();
			var entries = pending.entrySet().iterator();
			while (entries.hasNext()) {
				var entry = entries.next();
				var key = entry.getKey();
				var interval = entry.getValue();
				if (expired(key.start(), now)) {
					missed = true;
					entries.remove();
				} else if (key.start() + fineMs <= now && (interval.advanced || interval.closeAt <= now)) {
					sealed.merge(key.listener(), key.start(), Math::max);
					ready.add(key);
					reports.add(interval.report(key));
				}
			}
			boolean diskLimited = !reports.isEmpty() && store.ingest(reports, now);
			if (!diskLimited) ready.forEach(pending::remove);
			if (!reports.isEmpty() || truncated || missed)
				state = diskLimited || truncated ? "budget_rejected" : missed ? "partial" : "ok";
		} catch (IOException | RuntimeException failure) {
			if (!"disk_error".equals(state)) app.logger().warn("Could not write TCP listener metrics history");
			state = "disk_error";
		} finally {
			truncated = false;
			missed = false;
			admitted.clear();
			admitted.addAll(store.retainedSources(Metric.TCP));
			baselines.values().forEach(items -> admitted.addAll(items.keySet()));
			pending.keySet().forEach(key -> admitted.add(key.listener()));
			sealed.keySet().retainAll(admitted);
			if (listenerKeys.keySet().retainAll(admitted)) knownKeys = Map.copyOf(listenerKeys);
		}
	}

	private boolean expired(long start, long now) { return now > start + fineMs + latenessMs; }

	Map<Long, Metrics> query(long from, long to, int resolution, String key, String historyKey, String nodeIdentity, long now) throws IOException {
		var query = store.query(from, to, resolution, key, now);
		if (historyKey != null && nodeIdentity != null && (historyKey.equals(knownKeys.get(key))
				|| query.buckets().stream().flatMap(point -> point.sources().stream()).anyMatch(row -> matchingKey(row, historyKey)))) {
			query = store.queryRows(from, to, resolution, null, row -> row.counts().stream().anyMatch(count -> {
				var series = count.series();
				return series.component() == IDENTITY && historyKey.equals(series.toNodeId())
						&& (row.nodeId().equals(key) || nodeIdentity.equals(series.fromNodeId()));
			}), null, now);
		}
		var result = new HashMap<Long, Metrics>();
		var impacts = query.impacts();
		for (var point : query.buckets()) {
			long[][] values = new long[Measurement.values().length][FIELDS];
			boolean impacted = impacts.stream().anyMatch(impact -> impact.fromMs() < point.endMs() && impact.toMs() > point.startMs()
					&& (impact.nodeId().equals(key) || point.sources().stream().anyMatch(row -> impact.nodeId().equals(row.nodeId()))));
			for (var row : point.sources()) for (var count : row.counts()) {
				int component = count.series().component();
				if (component == IDENTITY) continue;
				int metric = component / FIELDS, field = component % FIELDS;
				values[metric][field] = saturating(values[metric][field], count.total());
			}
			result.put(point.startMs(), new Metrics(rate(values, Measurement.READ, resolution, impacted),
					rate(values, Measurement.WRITE, resolution, impacted), rate(values, Measurement.ACTIVE, resolution, impacted),
					rate(values, Measurement.OPEN, resolution, impacted), rate(values, Measurement.CLOSE, resolution, impacted)));
		}
		return result;
	}

	private static boolean matchingKey(TrafficTrendStore.Row row, String historyKey) {
		return row.counts().stream().anyMatch(count -> count.series().component() == IDENTITY && historyKey.equals(count.series().toNodeId()));
	}

	private Rate rate(long[][] values, Measurement measurement, int resolution, boolean impacted) {
		long[] aggregate = values[measurement.ordinal()];
		long samples = aggregate[SAMPLES];
		long covered = measurement == Measurement.ACTIVE ? samples * pollMs : aggregate[ELAPSED];
		boolean partial = impacted || aggregate[GAP] != 0 || samples != 0 && covered < resolution * 1000L;
		Double value = samples == 0 ? null : switch (measurement) {
			case READ, WRITE -> aggregate[VALUE] * 1000.0 / aggregate[ELAPSED] / 1024;
			case ACTIVE -> aggregate[VALUE] / (double) samples;
			case OPEN, CLOSE -> (double) aggregate[VALUE];
		};
		return new Rate(value, samples, partial);
	}

	@Override public void close() {
		try { store.close(); } catch (IOException failure) { app.logger().warn("Could not close TCP listener metrics history"); }
	}

	/**
	 * Accumulates TCP listener workload observations for one time bucket.
	 */
	private final class Interval {
		private final String nodeIdentity;
		private final String historyKey;
		private final long[][] values = new long[Measurement.values().length][FIELDS];
		private long samples;
		private long closeAt;
		private boolean advanced;

		Interval(String nodeIdentity, String historyKey) {
			this.nodeIdentity = nodeIdentity;
			this.historyKey = historyKey;
		}

		void add(Counters now, Counters prior, long closeAt) {
			this.closeAt = closeAt;
			samples++;
			long elapsed = prior != null && now.at() != null && prior.at() != null ? now.at() - prior.at() : 0;
			add(Measurement.ACTIVE, now.active(), 0);
			if (elapsed <= 0 || elapsed > MAX_INTERVAL_MS) {
				for (var metric : Measurement.values()) if (metric != Measurement.ACTIVE) values[metric.ordinal()][GAP] = 1;
				return;
			}
			add(Measurement.READ, delta(now.read(), prior.read()), elapsed);
			add(Measurement.WRITE, delta(now.written(), prior.written()), elapsed);
			add(Measurement.OPEN, delta(now.opened(), prior.opened()), elapsed);
			add(Measurement.CLOSE, delta(now.closed(), prior.closed()), elapsed);
		}

		private void add(Measurement measurement, Long amount, long elapsed) {
			long[] tally = values[measurement.ordinal()];
			if (amount == null || amount < 0) {
				tally[GAP] = 1;
				return;
			}
			tally[VALUE] = saturating(tally[VALUE], amount);
			tally[SAMPLES]++;
			tally[ELAPSED] += elapsed;
		}

		void markGap() {
			for (var value : values) value[GAP] = 1;
		}

		Report report(BucketKey key) {
			var counts = new ArrayList<Count>();
			counts.add(new Count(new Series(Metric.TCP, nodeIdentity, historyKey, null, IDENTITY), 1));
			for (var metric : Measurement.values()) {
				for (int field = 0; field < FIELDS; field++) {
					long value = values[metric.ordinal()][field];
					if (value > 0) counts.add(new Count(new Series(Metric.TCP, null, null, null, metric.ordinal() * FIELDS + field), value));
				}
			}
			long covered = Math.min(fineMs, samples * pollMs);
			return new Report(key.listener(), fineSeconds, List.of(new Bucket(key.start(), key.start() + fineMs,
					covered, covered < fineMs, counts)));
		}
	}

	private static long saturating(long left, long right) { return Long.MAX_VALUE - left < right ? Long.MAX_VALUE : left + right; }

	private static Long delta(Long value, Long previous) {
		return value != null && previous != null && previous >= 0 && value >= previous ? value - previous : null;
	}

	/**
	 * Captures a listener's cumulative counters at one observation time.
	 */
	private record Counters(Long at, Long read, Long written, Long active, Long opened, Long closed) {
		static Counters read(JsonObject row) {
			return new Counters(row.getLong("observedAt"), row.getLong("bytesRead"), row.getLong("bytesWritten"),
					row.getLong("activeConnections"), row.getLong("openedConnections"), row.getLong("closedConnections"));
		}
	}

	/**
	 * Selects the listener counter or gauge used to calculate workload.
	 */
	private enum Measurement { READ, WRITE, ACTIVE, OPEN, CLOSE }

	/**
	 * Identifies the workload bucket for one listener and start time.
	 */
	private record BucketKey(String listener, long start) {}

	/**
	 * Reports byte throughput and connection activity for one listener.
	 */
	record Metrics(Rate readKiBPerSecond, Rate writeKiBPerSecond, Rate activeConnections, Rate openedConnections, Rate closedConnections) {}
}
