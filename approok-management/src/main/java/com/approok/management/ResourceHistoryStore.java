package com.approok.management;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import com.approok.core.cluster.NodeResourceBuffer;
import com.approok.core.cluster.NodeGcHistory;
import com.approok.cache.InfrastructureHistorySampler.Kind;
import com.approok.cache.InfrastructureHistorySampler.Placement;
import com.approok.core.type.CacheMode;
import com.approok.core.cluster.NodeResourceSample;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.annotation.JsonInclude;

/** Single-writer resource gauge partitions. Each file commits its layers and sequence watermarks together. */
final class ResourceHistoryStore implements AutoCloseable {
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final int FORMAT = 1;
	private static final String SUFFIX = ".resources.json";
	private final ResourceHistoryConfig config;
	private final Path directory;
	private final Path pending;
	private final FileChannel owner;
	private final long partitionWidth;
	private final long partitionLimit;
	private final long manifestBytes;
	private final Map<Integer, ResourceHistoryConfig.Tier> tiers = new LinkedHashMap<>();
	private final TreeMap<Long, Index> index = new TreeMap<>();
	private final Map<Series, Integer> references = new HashMap<>();
	private long usedBytes;
	private boolean closed;

	ResourceHistoryStore(ResourceHistoryConfig config, String cluster) throws IOException {
		this.config = config;
		if (config.directory() == null) throw new IllegalArgumentException("Management resource history requires a directory");
		for (var tier : config.tiers()) tiers.put(tier.resolutionSeconds(), tier);
		partitionWidth = config.tiers().getLast().widthMs();
		partitionLimit = Math.min(config.maxDiskBytes() / 4, 8L * 1024 * 1024);
		directory = Files.createDirectories(Path.of(config.directory()).toAbsolutePath().normalize());
		pending = directory.resolve("pending.tmp");
		owner = FileChannel.open(directory.resolve("owner.lock"), CREATE, WRITE);
		try {
			if (owner.tryLock() == null) throw new IOException("Resource history is already open");
			Files.deleteIfExists(pending);
			var manifest = new Manifest(FORMAT, cluster, List.copyOf(tiers.keySet()));
			var metadata = directory.resolve("store.json");
			List<Path> partitions;
			try (var files = Files.list(directory)) {
				partitions = files.filter(path -> path.getFileName().toString().matches("[0-9]+\\.resources\\.json")).toList();
			}
			if (Files.exists(metadata)) {
				if (!manifest.equals(JSON.readValue(metadata.toFile(), Manifest.class))) throw new IOException("Resource history profile differs");
			} else {
				if (!partitions.isEmpty()) throw new IOException("Resource history manifest is missing");
				write(metadata, JSON.writeValueAsBytes(manifest));
			}
			manifestBytes = Files.size(metadata);
			for (var file : partitions) {
				long start = Long.parseLong(file.getFileName().toString().replace(SUFFIX, ""));
				long size = Files.size(file);
				if (size > partitionLimit || usedBytes + size > usableBytes()) throw new IOException("Resource history exceeds its disk budget");
				update(start, summarize(read(start), size));
			}
			if (references.size() > config.maxSeries()) throw new IOException("Resource history exceeds its series budget");
		} catch (IOException | RuntimeException failed) {
			try { owner.close(); } catch (IOException cleanup) { failed.addSuppressed(cleanup); }
			if (failed instanceof OverlappingFileLockException) throw new IOException("Resource history is already open");
			throw failed;
		}
	}

	/** Returns false when any partition is rejected. Accepted partitions remain durable and replayable. */
	synchronized boolean ingest(List<Input> inputs, long now) throws IOException {
		var batches = inputs.stream().map(input -> {
			var report = input.report();
			Integer interval = report.settings().sampleIntervalMs();
			var readings = report.readings().stream().map(reading -> new GaugeReading(reading.sequence(),
					reading.sample().measuredAt(), values(reading.sample()), false)).toList();
			return new Batch(report.nodeId(), input.name(), interval == null ? 0 : interval, null, readings,
					report.gc() == null ? List.of() : report.gc().slices(), report.gc() == null ? null : report.gc().loss());
		}).toList();
		return ingestBatches(batches, now);
	}

	synchronized boolean ingestInfrastructure(List<InfrastructureInput> inputs, long now) throws IOException {
		return ingestBatches(inputs.stream().map(input -> new Batch(input.resource().id(), input.resource().name(),
				input.intervalMs(), input.resource(), input.readings(), List.of(), null)).toList(), now);
	}

	private boolean ingestBatches(List<Batch> inputs, long now) throws IOException {
		requireOpen();
		maintain(now);
		var changes = new TreeMap<Long, Map<Batch, Changes>>();
		for (var input : inputs) {
			for (var reading : input.gauges())
				if (accepts(reading.measuredAt(), now))
					changes(changes, input, reading.measuredAt()).gauges().add(reading);
			if (config.gc().enabled())
				for (var slice : input.gc())
					if (accepts(slice.startMs(), now)) changes(changes, input, slice.startMs()).gc().add(slice);
		}
		boolean accepted = true;
		for (var change : changes.entrySet()) {
			long start = change.getKey();
			var saved = index.containsKey(start) ? read(start) : new Partition(start, List.of());
			var sources = new LinkedHashMap<String, Source>();
			saved.sources().forEach(source -> sources.put(source.nodeId(), source));
			boolean modified = false;
			for (var input : change.getValue().entrySet()) {
				var key = input.getKey().id();
				var updated = merge(sources.get(key), input.getKey(), input.getValue(), now);
				if (updated != sources.get(key)) {
					sources.put(key, updated);
					modified = true;
				}
			}
			if (modified && !commit(new Partition(start, List.copyOf(sources.values())))) accepted = false;
		}
		return accepted;
	}

	private boolean accepts(long time, long now) {
		return time >= 0 && time <= now + 30_000 && !expired(bucket(time, partitionWidth), config.tiers().getLast(), now);
	}

	private Changes changes(Map<Long, Map<Batch, Changes>> changes, Batch input, long time) {
		return changes.computeIfAbsent(bucket(time, partitionWidth), ignored -> new LinkedHashMap<>())
				.computeIfAbsent(input, ignored -> new Changes(new ArrayList<>(), new ArrayList<>()));
	}

	private Source merge(Source previous, Batch input, Changes changes, long now) {
		var records = new LinkedHashMap<RowKey, Row>();
		if (previous != null) previous.rows().forEach(row -> records.put(new RowKey(row.resolutionSeconds(), row.startMs()), row));
		long priorGauge = previous == null ? 0 : previous.sequence();
		long priorGc = previous == null ? 0 : previous.gcSequence();
		long last = priorGauge;
		for (var reading : changes.gauges()) {
			if (reading.sequence() <= last) continue;
			var values = reading.values();
			if (values.isEmpty() && reading.worker() == null) continue;
			long measured = reading.measuredAt();
			boolean recorded = false;
			for (var tier : tiers.values()) {
				long start = bucket(measured, tier.widthMs());
				if (expired(start, tier, now)) continue;
				var key = new RowKey(tier.resolutionSeconds(), start);
				var gauges = new EnumMap<Metric, Gauge>(Metric.class);
				var prior = records.get(key);
				if (prior != null) gauges.putAll(prior.gauges());
				values.forEach((metric, value) -> {
					long weight = metric.rate() ? reading.observedNanos() : 0;
					gauges.compute(metric, (ignored, old) -> old == null ? Gauge.first(value, measured, reading.partial(), weight)
							: old.add(value, measured, reading.partial(), weight));
				});
				var worker = prior == null ? null : prior.worker();
				if (reading.worker() != null) worker = worker == null ? reading.worker() : worker.add(reading.worker());
				records.put(key, new Row(tier.resolutionSeconds(), start, gauges, prior == null ? null : prior.gc(), worker));
				recorded = true;
			}
			if (recorded) last = reading.sequence();
		}
		long lastGc = priorGc;
		for (var slice : changes.gc()) {
			if (slice.sequence() <= lastGc) continue;
			for (var tier : tiers.values()) {
				long start = bucket(slice.startMs(), tier.widthMs());
				if (expired(start, tier, now)) continue;
				var key = new RowKey(tier.resolutionSeconds(), start);
				var prior = records.get(key);
				var gc = prior == null || prior.gc() == null ? new Gc(0, 0, 0, 0, 0) : prior.gc();
				records.put(key, new Row(tier.resolutionSeconds(), start, prior == null ? Map.of() : prior.gauges(), gc.add(slice),
						prior == null ? null : prior.worker()));
				lastGc = slice.sequence();
			}
		}
		if (last == priorGauge && lastGc == priorGc) return previous;
		var loss = previous == null ? null : previous.gcLoss();
		if (lastGc != priorGc) loss = combine(loss, input.gcLoss());
		return new Source(input.id(), input.name(), input.interval(), last, List.copyOf(records.values()), lastGc, loss, input.resource());
	}

	private void maintain(long now) throws IOException {
		var due = index.entrySet().stream().filter(entry -> entry.getValue().expiresAt() <= now).map(Map.Entry::getKey).toList();
		for (long start : due) {
			var sources = new ArrayList<Source>();
			for (var source : read(start).sources()) {
				var retained = source.rows().stream().filter(row -> !expired(row.startMs(), tiers.get(row.resolutionSeconds()), now)).toList();
				if (!retained.isEmpty()) sources.add(new Source(source.nodeId(), source.name(), source.intervalMs(), source.sequence(),
						retained, source.gcSequence(), source.gcLoss(), source.resource()));
			}
			if (sources.isEmpty()) {
				Files.delete(file(start));
				update(start, null);
			} else if (!commit(new Partition(start, sources))) throw new IOException("Could not compact resource history");
		}
	}

	private boolean commit(Partition partition) throws IOException {
		byte[] data = JSON.writeValueAsBytes(partition);
		var before = index.get(partition.startMs());
		if (data.length > partitionLimit || usedBytes - (before == null ? 0 : before.bytes()) + data.length > usableBytes()) return false;
		var after = summarize(partition, data.length);
		int series = references.size();
		if (before != null) for (var removed : before.series()) if (!after.series().contains(removed) && references.get(removed) == 1) series--;
		for (var added : after.series()) if (!references.containsKey(added)) series++;
		if (series > config.maxSeries()) return false;
		write(file(partition.startMs()), data);
		update(partition.startMs(), after);
		return true;
	}

	private long usableBytes() { return config.maxDiskBytes() - manifestBytes - partitionLimit; }

	private Index summarize(Partition partition, long bytes) {
		var series = new HashSet<Series>();
		var sources = new HashMap<String, Archived>();
		long expiresAt = Long.MAX_VALUE;
		for (var source : partition.sources()) {
			var observed = new EnumMap<Metric, Long>(Metric.class);
			long gcAt = 0;
			long workerAt = 0;
			for (var row : source.rows()) {
				var tier = tiers.get(row.resolutionSeconds());
				expiresAt = Math.min(expiresAt, expiresAt(row.startMs(), tier));
				row.gauges().forEach((metric, gauge) -> {
					series.add(new Series(source.nodeId(), metric.name()));
					observed.merge(metric, gauge.measuredAt(), Math::max);
				});
				if (row.gc() != null) {
					gcAt = Math.max(gcAt, row.gc().latestEndMs());
					for (String metric : List.of("GC_PAUSE_COUNT", "GC_PAUSE_TOTAL", "GC_PAUSE_MAX")) series.add(new Series(source.nodeId(), metric));
				}
				if (row.worker() != null) {
					workerAt = Math.max(workerAt, row.worker().measuredAt());
					for (String metric : List.of("QUEUE_WORKER_COMPLETED", "QUEUE_WORKER_FAILED", "QUEUE_WORKER_EXECUTION_P95"))
						series.add(new Series(source.nodeId(), metric));
				}
			}
			long latest = Math.max(Math.max(gcAt, workerAt), observed.values().stream().mapToLong(Long::longValue).max().orElse(0));
			sources.put(source.nodeId(), new Archived(source.nodeId(), source.name(), latest,
					observed.keySet().stream().anyMatch(metric -> metric.family().equals("jvm")),
					observed.keySet().stream().anyMatch(metric -> metric.family().equals("environment")), gcAt > 0, source.gcLoss(), source.resource()));
		}
		return new Index(bytes, expiresAt, series, sources);
	}

	private void update(long start, Index next) {
		var old = index.remove(start);
		if (old != null) {
			usedBytes -= old.bytes();
			old.series().forEach(key -> references.computeIfPresent(key, (ignored, count) -> count == 1 ? null : count - 1));
		}
		if (next != null) {
			usedBytes += next.bytes();
			next.series().forEach(key -> references.merge(key, 1, Integer::sum));
			index.put(start, next);
		}
	}

	synchronized List<Archived> archived() {
		var sources = new HashMap<String, Archived>();
		for (var partition : index.values()) partition.sources().forEach((id, source) -> sources.merge(id, source, (a, b) ->
				new Archived(id, b.name(), Math.max(a.lastMeasuredAt(), b.lastMeasuredAt()), a.jvm() || b.jvm(), a.environment() || b.environment(),
						a.gc() || b.gc(), combine(a.gcLoss(), b.gcLoss()), b.resource())));
		return List.copyOf(sources.values());
	}

	private static NodeGcHistory.Loss combine(NodeGcHistory.Loss current, NodeGcHistory.Loss other) {
		return current == null ? other : current.include(other);
	}

	synchronized List<Point> query(String node, long from, long to, int resolution, long now) throws IOException {
		requireOpen();
		var tier = tiers.get(resolution);
		if (tier == null || from < 0 || to <= from || from % tier.widthMs() != 0 || to % tier.widthMs() != 0
				|| to > bucket(now, tier.widthMs()) + tier.widthMs() || (to - from) / tier.widthMs() > config.maxQueryBuckets()) {
			throw new IllegalArgumentException("Select an aligned UTC range within the configured bucket limit");
		}
		var selected = new HashMap<Long, Point>();
		NodeGcHistory.Loss loss = null;
		for (var entry : index.values()) {
			var source = entry.sources().get(node);
			if (source != null) loss = combine(loss, source.gcLoss());
		}
		for (long partition : index.subMap(bucket(from, partitionWidth), true, to, false).keySet()) {
			for (var source : read(partition).sources()) {
				if (!node.equals(source.nodeId())) continue;
				for (var row : source.rows()) {
					if (row.startMs() < from || row.startMs() >= to || row.resolutionSeconds() != resolution || expired(row.startMs(), tier, now)) continue;
					long expected = Math.max(1, tier.widthMs() / Math.max(1, source.intervalMs()));
					var gauges = new EnumMap<Metric, Value>(Metric.class);
					boolean open = row.startMs() + tier.widthMs() > now;
					row.gauges().forEach((metric, g) -> gauges.put(metric, g.point(open, expected, tier.widthMs())));
					long end = row.startMs() + tier.widthMs();
					boolean lost = loss != null && loss.fromMs() < end && loss.toMs() > row.startMs();
					selected.put(row.startMs(), new Point(row.startMs(), end, gauges,
							row.gc() == null ? null : row.gc().point(tier.resolutionSeconds(), lost),
							row.worker() == null ? null : row.worker().point(open, tier.widthMs())));
				}
			}
		}
		var result = new ArrayList<Point>();
		for (long start = from; start < to; start += tier.widthMs())
			result.add(selected.getOrDefault(start, new Point(start, start + tier.widthMs(), Map.of(), null, null)));
		return result;
	}

	synchronized Usage usage() { return new Usage(usedBytes + manifestBytes, config.maxDiskBytes(), references.size(), config.maxSeries()); }

	private static Map<Metric, Double> values(NodeResourceSample sample) {
		var result = new EnumMap<Metric, Double>(Metric.class);
		var jvm = sample.jvm();
		if (jvm != null) {
			put(result, Metric.JVM_CPU, jvm.cpuPercent()); put(result, Metric.HEAP_USED, jvm.heapUsedBytes());
			put(result, Metric.HEAP_COMMITTED, jvm.heapCommittedBytes()); put(result, Metric.HEAP_MAX, jvm.heapMaxBytes());
		}
		var environment = sample.environment();
		if (environment != null) {
			put(result, Metric.ENV_CPU, environment.cpuPercent()); put(result, Metric.RAM_USED, environment.ramUsedBytes());
			put(result, Metric.RAM_TOTAL, environment.ramTotalBytes());
		}
		return result;
	}

	private static void put(Map<Metric, Double> values, Metric metric, Number number) {
		if (number == null) return;
		double value = number.doubleValue();
		if (Double.isFinite(value) && value >= 0 && (!metric.unit().equals("percent") || value <= 100)) values.put(metric, value);
	}

	private static long expiresAt(long start, ResourceHistoryConfig.Tier tier) { return start + tier.widthMs() + tier.retentionSeconds() * 1000L; }
	private static boolean expired(long start, ResourceHistoryConfig.Tier tier, long now) { return expiresAt(start, tier) <= now; }
	static long bucket(long time, long width) { return Math.floorDiv(time, width) * width; }
	private Path file(long start) { return directory.resolve(start + SUFFIX); }

	private Partition read(long start) throws IOException {
		var partition = JSON.readValue(file(start).toFile(), Partition.class);
		if (partition.startMs() != start) throw new IOException("Resource history partition does not match its name");
		return partition;
	}

	private void write(Path file, byte[] bytes) throws IOException {
		try (var channel = FileChannel.open(pending, CREATE, TRUNCATE_EXISTING, WRITE)) {
			var data = ByteBuffer.wrap(bytes);
			while (data.hasRemaining()) channel.write(data);
			channel.force(true);
		}
		Files.move(pending, file, ATOMIC_MOVE, REPLACE_EXISTING);
	}

	private void requireOpen() throws IOException { if (closed) throw new IOException("Resource history is closed"); }
	@Override public synchronized void close() throws IOException {
		if (!closed) { closed = true; owner.close(); }
	}

	/**
	 * Identifies the resource and infrastructure measurements stored as time series.
	 */
	enum Metric {
		JVM_CPU("jvm", "percent"), HEAP_USED("jvm", "bytes"), HEAP_COMMITTED("jvm", "bytes"), HEAP_MAX("jvm", "bytes"),
		ENV_CPU("environment", "percent"), RAM_USED("environment", "bytes"), RAM_TOTAL("environment", "bytes"),
		QUEUE_WAITING("queue", "records"), CACHE_ENTRIES("cache", "records"), CACHE_PENDING("cache", "operations"),
		CACHE_READS_PER_SECOND("cache", "operations/s"), CACHE_WRITES_PER_SECOND("cache", "operations/s"),
		QUEUE_ENQUEUE_PER_SECOND("queue", "records/s"), QUEUE_DEQUEUE_PER_SECOND("queue", "records/s"),
		QUEUE_WORKER_WAITING("queue", "records"), QUEUE_WORKER_RUNNING("queue", "records"),
		PRODUCER_QUEUE_DEPTH("producer", "records"), PRODUCER_QUEUE_CAPACITY("producer", "records"),
		PRODUCER_SUBMITTED_PER_SECOND("producer", "records/s"), PRODUCER_DROPPED_PER_SECOND("producer", "records/s");
		private final String family;
		private final String unit;
		Metric(String family, String unit) { this.family = family; this.unit = unit; }
		String family() { return family; }
		String unit() { return unit; }
		boolean rate() {
			return switch (this) {
				case CACHE_READS_PER_SECOND, CACHE_WRITES_PER_SECOND, QUEUE_ENQUEUE_PER_SECOND, QUEUE_DEQUEUE_PER_SECOND,
						PRODUCER_SUBMITTED_PER_SECOND, PRODUCER_DROPPED_PER_SECOND -> true;
				default -> false;
			};
		}
	}

	/**
	 * Associates a node's resource report with its display name before storage.
	 */
	record Input(String name, NodeResourceBuffer.Report report) {}
	/**
	 * Identifies the infrastructure resource and its reporting node across samples.
	 */
	record InfrastructureResource(String id, String nodeId, String nodeName, String name, Kind kind,
			@JsonInclude(JsonInclude.Include.NON_NULL) CacheMode mode, Placement placement,
			@JsonInclude(JsonInclude.Include.NON_NULL) String instanceId) {
		InfrastructureResource(String id, String nodeId, String nodeName, String name, Kind kind, CacheMode mode, Placement placement) {
			this(id, nodeId, nodeName, name, kind, mode, placement, null);
		}
	}
	/**
	 * Collects a set of readings and the expected sample interval for one resource.
	 */
	record InfrastructureInput(InfrastructureResource resource, int intervalMs, List<GaugeReading> readings) {}
	/**
	 * Holds the gauges and optional worker activity observed at one sample sequence.
	 */
	record GaugeReading(long sequence, long measuredAt, Map<Metric, Double> values, boolean partial, long observedNanos, WorkerCounters worker) {
		GaugeReading(long sequence, long measuredAt, Map<Metric, Double> values, boolean partial) {
			this(sequence, measuredAt, values, partial, 0);
		}
		GaugeReading(long sequence, long measuredAt, Map<Metric, Double> values, boolean partial, long observedNanos) {
			this(sequence, measuredAt, values, partial, observedNanos, null);
		}
	}
	/**
	 * Describes an instance with retained history even when it no longer reports.
	 */
	record Archived(String nodeId, String name, long lastMeasuredAt, boolean jvm, boolean environment, boolean gc,
			NodeGcHistory.Loss gcLoss, InfrastructureResource resource) {}
	/**
	 * Summarizes the byte and series budgets and current storage use.
	 */
	record Usage(long usedBytes, long maxDiskBytes, int series, int maxSeries) {}
	/**
	 * Combines the measurements and optional pause or worker data for one interval.
	 */
	record Point(long fromMs, long toMs, Map<Metric, Value> metrics, @JsonInclude(JsonInclude.Include.NON_NULL) GcPoint gc,
			@JsonInclude(JsonInclude.Include.NON_NULL) WorkerPoint worker) {}
	/**
	 * Summarizes measured pauses and the observation coverage of a query bucket.
	 */
	record GcPoint(Long count, Double totalMs, Double longestMs, int observedSeconds, int expectedSeconds, boolean lateDataLost) {}
	/**
	 * Summarizes worker activity and execution latency for a query bucket.
	 */
	record WorkerPoint(long completed, long failed, Integer executionP95Ms, long executionLatencySamples, boolean executionP95Overflow,
			double observedSeconds, boolean partial) {}
	/**
	 * Reports the count, average, peak, and latest value of a sampled gauge.
	 */
	record Value(long count, double average, double peak, double last, long measuredAt, boolean partial,
			@JsonInclude(JsonInclude.Include.NON_NULL) Double observedSeconds) {}
	/**
	 * Groups the readings for one source before they are applied to stored partitions.
	 */
	private record Batch(String id, String name, int interval, InfrastructureResource resource, List<GaugeReading> gauges,
			List<NodeGcHistory.Slice> gc, NodeGcHistory.Loss gcLoss) {}
	/**
	 * Holds the new gauge samples and JVM pause slices selected for storage.
	 */
	private record Changes(List<GaugeReading> gauges, List<NodeGcHistory.Slice> gc) {}
	/**
	 * Records the storage format and resolutions of a cluster's history.
	 */
	private record Manifest(int version, String cluster, List<Integer> resolutions) {}
	/**
	 * Identifies a stored metric for one source.
	 */
	private record Series(String nodeId, String metric) {}
	/**
	 * Tracks partition size, expiration, and the sources and series it contains.
	 */
	private record Index(long bytes, long expiresAt, Set<Series> series, Map<String, Archived> sources) {}
	/**
	 * Groups the stored history for one partition boundary.
	 */
	private record Partition(long startMs, List<Source> sources) {}
	/**
	 * Keeps one source's historical rows and position for incremental collection.
	 */
	private record Source(String nodeId, String name, int intervalMs, long sequence, List<Row> rows, long gcSequence,
			@JsonInclude(JsonInclude.Include.NON_NULL) NodeGcHistory.Loss gcLoss,
			@JsonInclude(JsonInclude.Include.NON_NULL) InfrastructureResource resource) {}
	/**
	 * Identifies an aggregation bucket by resolution and start time.
	 */
	private record RowKey(int resolutionSeconds, long startMs) {}
	/**
	 * Holds the persisted aggregates for one history bucket.
	 */
	private record Row(int resolutionSeconds, long startMs, Map<Metric, Gauge> gauges, @JsonInclude(JsonInclude.Include.NON_NULL) Gc gc,
			@JsonInclude(JsonInclude.Include.NON_NULL) WorkerCounters worker) {}
	/**
	 * Captures the worker counters and latency bins from one observation window.
	 */
	record WorkerCounters(long completed, long failed, long[] latency, long observedNanos, long measuredAt, boolean partial) {
		WorkerCounters add(WorkerCounters other) {
			var bins = latency.clone();
			for (int i = 0; i < bins.length; i++) bins[i] = Math.addExact(bins[i], other.latency[i]);
			return new WorkerCounters(Math.addExact(completed, other.completed), Math.addExact(failed, other.failed), bins,
					observedNanos + other.observedNanos, Math.max(measuredAt, other.measuredAt), partial || other.partial);
		}

		WorkerPoint point(boolean open, long bucketWidthMs) {
			long count = Math.addExact(completed, failed);
			int bin = 0;
			long target = count - count / 20;
			while (bin < latency.length - 1 && target > latency[bin]) target -= latency[bin++];
			var bounds = PerformanceTrendCounters.UPPER_BOUNDS_MS;
			Integer p95 = count == 0 ? null : bounds.get(Math.min(bin, bounds.size() - 1));
			return new WorkerPoint(completed, failed, p95, count, count > 0 && bin == latency.length - 1,
					observedNanos / 1_000_000_000.0, open || partial || observedNanos < bucketWidthMs * 1_000_000);
		}
	}
	/**
	 * Accumulates JVM pause counts, timings, and coverage for a storage bucket.
	 */
	private record Gc(long count, long totalNanos, long maxNanos, int observedSeconds, long latestEndMs) {
		Gc add(NodeGcHistory.Slice slice) {
			return new Gc(count + slice.count(), totalNanos + slice.totalNanos(), Math.max(maxNanos, slice.maxNanos()),
					observedSeconds + slice.observedSeconds(), Math.max(latestEndMs, slice.startMs() + 1000));
		}
		GcPoint point(int seconds, boolean lost) {
			boolean known = count > 0 || observedSeconds == seconds && !lost;
			return new GcPoint(known ? count : null, known ? totalNanos / 1_000_000.0 : null,
					known ? maxNanos / 1_000_000.0 : null, observedSeconds, seconds, lost);
		}
	}
	/**
	 * Accumulates measurements needed to return average, peak, and latest values.
	 */
	private record Gauge(long count, double sum, double peak, double last, long measuredAt,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean partial,
			@JsonInclude(JsonInclude.Include.NON_DEFAULT) long observedNanos) {
		static Gauge first(double value, long time, boolean partial, long nanos) {
			return new Gauge(1, value * Math.max(1, nanos), value, value, time, partial, nanos);
		}
		Gauge add(double value, long time, boolean incomplete, long nanos) {
			return new Gauge(count + 1, sum + value * Math.max(1, nanos), Math.max(peak, value), time < measuredAt ? last : value,
					Math.max(time, measuredAt), partial || incomplete, observedNanos + nanos);
		}
		Value point(boolean open, long expected, long bucketWidthMs) {
			boolean rate = observedNanos > 0;
			boolean incomplete = open || partial || (rate ? observedNanos < bucketWidthMs * 1_000_000 : count < expected);
			return new Value(count, sum / (rate ? observedNanos : count), peak, last, measuredAt, incomplete,
					rate ? observedNanos / 1_000_000_000.0 : null);
		}
	}
}
