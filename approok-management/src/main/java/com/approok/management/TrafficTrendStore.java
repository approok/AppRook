package com.approok.management;

import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.TRUNCATE_EXISTING;
import static java.nio.file.StandardOpenOption.WRITE;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.zip.CRC32C;

import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Report;
import com.approok.core.traffic.TrafficTrendCounters.Series;
import com.fasterxml.jackson.databind.ObjectMapper;

/** A single-owner store. Every UTC coarse partition contains its fine rows and both rollups in one atomic file. */
final class TrafficTrendStore implements AutoCloseable {
	private static final ObjectMapper JSON = new ObjectMapper();
	private static final int FORMAT = 1;
	static final int MAX_QUERY_POINTS = 10_000;
	private static final String SUFFIX = ".trend.json";
	private static final int MAX_TRACKED_ISSUES = 4096;
	private static final int MAX_REPORTED_ISSUES = 256;
	private static final long ISSUE_AGE_MS = 24L * 3600_000;
	private final TrendConfig config;
	private final Path directory;
	private final Path pending;
	private final FileChannel owner;
	private final FileLock lock;
	private final long latenessMs;
	private final long partitionCap;
	private final long logicalDiskCap;
	private final int maxSeries;
	private final Map<Stream, Integer> series = new HashMap<>();
	private final TreeMap<Long, Usage> index = new TreeMap<>();
	private final long[] tierBytes = new long[3];
	private long usedBytes;
	private long lateRejected;
	private long budgetRejected;
	private long ioFailures;
	private boolean issueTrackingLimited;
	private final Map<IssueKey, IssueRevision> issues = new LinkedHashMap<>();
	private boolean closed;

	TrafficTrendStore(TrendConfig config, String clusterName) throws IOException {
		this(config, clusterName, Integer.MAX_VALUE);
	}

	TrafficTrendStore(TrendConfig config, String clusterName, int maxSeries) throws IOException {
		this.config = config;
		this.maxSeries = maxSeries;
		latenessMs = config.allowedLatenessSeconds() * 1000L;
		partitionCap = Math.min(16L * 1024 * 1024, config.maxDiskBytes() / 4);
		directory = Files.createDirectories(Path.of(config.directory()).toAbsolutePath().normalize());
		pending = directory.resolve("pending.tmp");
		owner = FileChannel.open(directory.resolve("owner.lock"), CREATE, WRITE);
		try {
			try { lock = owner.tryLock(); }
			catch (OverlappingFileLockException busy) { throw new IOException("Traffic trend directory already has an owner", busy); }
			if (lock == null) throw new IOException("Traffic trend directory already has an owner");
			Files.deleteIfExists(pending);
			var manifest = new Manifest(FORMAT, clusterName, config.allowedLatenessSeconds(),
					config.tiers().stream().map(TrendConfig.Tier::resolutionSeconds).toList());
			Path metadata = directory.resolve("store.json");
			var files = partitionPaths();
			if (Files.exists(metadata)) {
				if (!manifest.equals(JSON.readValue(metadata.toFile(), Manifest.class))) {
					throw new IOException("Traffic trend directory belongs to another cluster, format, lateness or resolution profile");
				}
			} else {
				if (!files.isEmpty()) throw new IOException("Traffic trend directory is missing its manifest");
				atomicWrite(metadata, JSON.writeValueAsBytes(manifest));
			}
			logicalDiskCap = config.maxDiskBytes() - partitionCap - Files.size(metadata);
			for (Path file : files) {
				long start = Long.parseLong(file.getFileName().toString().replace(SUFFIX, ""));
				var data = read(start);
				updateIndex(start, usage(data, Files.size(file)));
			}
			if (usedBytes > logicalDiskCap) throw new IOException("Existing traffic trend files exceed the configured disk budget");
			if (series.size() > maxSeries) throw new IOException("Existing performance history exceeds the configured series budget");
		} catch (IOException | RuntimeException failure) {
			try { owner.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
			throw failure;
		}
	}

	private List<Path> partitionPaths() throws IOException {
		try (var entries = Files.list(directory)) {
			return entries.filter(path -> path.getFileName().toString().matches("[0-9]+\\.trend\\.json")).toList();
		}
	}

	/** Commits each affected coarse partition once. Replays never increment counts. */
	synchronized boolean ingest(List<Report> reports, long now) throws IOException {
		requireOpen();
		issues.entrySet().removeIf(entry -> entry.getKey().startMs() + ISSUE_AGE_MS + latenessMs < now);
		boolean limited = false;
		try {
			var changes = new TreeMap<Long, List<Row>>();
			for (var report : reports) {
				for (var bucket : report.buckets()) {
					changes.computeIfAbsent(bucketStart(bucket.startMs(), width(2)), ignored -> new ArrayList<>())
							.add(new Row(bucket.startMs(), report.nodeId(), bucket.revision(), bucket.coveredMs(),
									bucket.partial(), bucket.counts()));
				}
			}
			for (var change : changes.entrySet()) {
				long start = change.getKey();
				var previous = index.containsKey(start) ? read(start) : new Partition(start, List.of(), List.of(), List.of());
				var fine = byKey(previous.fine());
				var affected = new HashSet<Key>();
				var updates = new HashMap<Key, Row>();
				for (Row candidate : change.getValue()) {
					Row old = fine.get(candidate.key());
					if (old != null && old.revision() >= candidate.revision()) continue;
					if (now > finalizedAt(candidate.startMs(), 0)) {
						if (candidate.startMs() + ISSUE_AGE_MS + latenessMs < now) {
							issueTrackingLimited = true;
							continue;
						}
						boolean known = old != null || previous.coarse().stream().noneMatch(row -> row.nodeId().equals(candidate.nodeId()));
						if (recordIssue(candidate, "late", known)) lateRejected++;
						continue;
					}
					fine.put(candidate.key(), candidate);
					updates.put(candidate.key(), candidate);
					affected.add(new Key(bucketStart(candidate.startMs(), width(1)), candidate.nodeId()));
				}
				if (affected.isEmpty()) continue;
				var middle = byKey(previous.middle());
				var coarse = byKey(previous.coarse());
				var sources = new HashSet<String>();
				for (Key key : affected) {
					middle.put(key, aggregate(fine, key, 1));
					sources.add(key.nodeId());
				}
				for (String source : sources) {
					var key = new Key(start, source);
					coarse.put(key, aggregate(middle, key, 2));
				}
				try {
					if (write(new Partition(start, sorted(fine), sorted(middle), sorted(coarse)))) {
						for (var row : updates.values()) resolveIssues(row);
					} else {
						limited = true;
						for (var row : updates.values()) if (recordIssue(row, "budget", true)) budgetRejected++;
					}
				} catch (IOException failure) {
					for (var row : updates.values()) recordIssue(row, "disk", true);
					throw failure;
				}
			}
			return limited;
		} catch (IOException failure) {
			ioFailures++;
			throw failure;
		}
	}

	private boolean recordIssue(Row row, String reason, boolean known) {
		var key = new IssueKey(row.startMs(), row.nodeId(), reason);
		var old = issues.get(key);
		if (old != null && old.revision() >= row.revision()) return false;
		if (old == null && issues.size() >= MAX_TRACKED_ISSUES) {
			issueTrackingLimited = true;
			return false;
		}
		issues.put(key, new IssueRevision(row.revision(), known));
		return true;
	}

	private void resolveIssues(Row row) {
		for (String reason : List.of("late", "budget", "disk")) {
			var key = new IssueKey(row.startMs(), row.nodeId(), reason);
			var issue = issues.get(key);
			if (issue != null && issue.revision() <= row.revision()) issues.put(key, new IssueRevision(issue.revision(), false));
		}
	}

	/** Compacts only a previously committed partition with its finalized parent rows present. */
	synchronized void maintain(long now) throws IOException {
		requireOpen();
		try {
			var due = index.entrySet().stream().filter(entry -> entry.getValue().cleanupAt() <= now)
					.map(Map.Entry::getKey).toList();
			for (long start : due) {
				var previous = read(start);
				var fine = retained(previous.fine(), previous.middle(), 0, now);
				var middle = retained(previous.middle(), previous.coarse(), 1, now);
				var coarse = retained(previous.coarse(), List.of(), 2, now);
				if (coarse.isEmpty() && middle.isEmpty() && fine.isEmpty()) {
					Files.delete(file(start));
					updateIndex(start, null);
				} else if ((fine.size() != previous.fine().size() || middle.size() != previous.middle().size()
						|| coarse.size() != previous.coarse().size()) && !write(new Partition(start, fine, middle, coarse))) {
					throw new IOException("Traffic trend compaction exceeded its reserved space");
				}
			}
		} catch (IOException failure) {
			ioFailures++;
			throw failure;
		}
	}

	private List<Row> retained(List<Row> rows, List<Row> parents, int tier, long now) {
		var parentKeys = byKey(parents);
		return rows.stream().filter(row -> now < cleanupAt(row.startMs(), tier)
				|| tier < 2 && !parentKeys.containsKey(new Key(bucketStart(row.startMs(), width(tier + 1)), row.nodeId())))
				.toList();
	}

	private long cleanupAt(long start, int tier) {
		long age = start + width(tier) + 1000L * config.tiers().get(tier).retentionSeconds();
		int parent = Math.min(tier + 1, 2);
		return Math.max(age, finalizedAt(bucketStart(start, width(parent)), parent) + 1);
	}

	private long finalizedAt(long start, int tier) { return start + width(tier) + latenessMs; }
	private long width(int tier) { return config.tiers().get(tier).widthMs(); }

	private Row aggregate(Map<Key, Row> childRows, Key key, int tier) {
		var counts = new HashMap<Series, Count>();
		long covered = 0;
		boolean partial = false;
		for (Row child : childRows.values()) {
			if (!key.nodeId().equals(child.nodeId()) || child.startMs() < key.startMs()
					|| child.startMs() >= key.startMs() + width(tier)) continue;
			covered += child.coveredMs();
			partial |= child.partial();
			for (var count : child.counts()) {
				var old = counts.get(count.series());
				if (old == null) {
					counts.put(count.series(), count);
					continue;
				}
				long total;
				if (Long.MAX_VALUE - old.total() < count.total()) {
					total = Long.MAX_VALUE;
					partial = true;
				} else {
					total = old.total() + count.total();
				}
				Long last = old.lastObservedAt();
				if (count.lastObservedAt() != null && (last == null || count.lastObservedAt() > last)) last = count.lastObservedAt();
				counts.put(count.series(), new Count(count.series(), total, last));
			}
		}
		return new Row(key.startMs(), key.nodeId(), 0, covered, partial || covered < width(tier), List.copyOf(counts.values()));
	}

	Query query(long from, long to, int resolution, String source, long now) throws IOException {
		return query(from, to, resolution, source, null, now);
	}

	Query query(long from, long to, int resolution, String source, Metric metric, long now) throws IOException {
		return querySeries(from, to, resolution, source, metric == null ? null : series -> series.metric() == metric, now);
	}

	Query querySeries(long from, long to, int resolution, String source, Predicate<Series> filter, long now) throws IOException {
		return queryRows(from, to, resolution, source, null, filter, now);
	}

	synchronized Query queryRows(long from, long to, int resolution, String source, Predicate<Row> rowFilter,
			Predicate<Series> filter, long now) throws IOException {
		requireOpen();
		int tier = -1;
		for (int i = 0; i < 3; i++) if (config.tiers().get(i).resolutionSeconds() == resolution) tier = i;
		if (tier < 0 || from < 0 || to <= from || to > bucketStart(now, width(2)) + width(2)
				|| from % width(tier) != 0 || to % width(tier) != 0 || (to - from) / width(tier) > config.maxQueryBuckets()) {
			throw new IllegalArgumentException("Use an aligned UTC range and a configured trend resolution within the bucket limit");
		}
		var rows = new HashMap<Long, List<Row>>();
		int points = 0;
		for (long partition : index.subMap(bucketStart(from, width(2)), true, to, false).keySet()) {
			for (var row : read(partition).rows(tier)) {
				if (row.startMs() < from || row.startMs() >= to || source != null && !source.equals(row.nodeId())
						|| rowFilter != null && !rowFilter.test(row)) continue;
				var counts = filter == null ? row.counts() : row.counts().stream().filter(count -> filter.test(count.series())).toList();
				points += 1 + counts.size();
				if (points > MAX_QUERY_POINTS) throw new IllegalArgumentException("Trend query exceeds its point limit; narrow the range or source");
				var selected = filter == null ? row : new Row(row.startMs(), row.nodeId(), row.revision(), row.coveredMs(), row.partial(), counts);
				rows.computeIfAbsent(row.startMs(), ignored -> new ArrayList<>()).add(selected);
			}
		}
		var result = new ArrayList<Point>();
		for (long start = from; start < to; start += width(tier)) {
			var observations = rows.getOrDefault(start, List.of());
			result.add(new Point(start, start + width(tier), now > finalizedAt(start, tier),
					observations.isEmpty() ? "missing" : "reported", observations));
		}
		var affected = issues.entrySet().stream().filter(entry -> entry.getValue().visible())
				.map(Map.Entry::getKey).filter(key -> key.startMs() >= from && key.startMs() < to
						&& (source == null || source.equals(key.nodeId())))
				.limit(MAX_REPORTED_ISSUES + 1L).map(key -> new Impact(key.startMs(), key.startMs() + width(0), key.nodeId(), key.reason())).toList();
		return new Query(resolution, "per_source", lateRejected, budgetRejected, ioFailures, result,
			affected.stream().limit(MAX_REPORTED_ISSUES).toList(), issueTrackingLimited || affected.size() > MAX_REPORTED_ISSUES);
	}

	synchronized Health health() {
		long manifestBytes = config.maxDiskBytes() - partitionCap - logicalDiskCap;
		return new Health(usedBytes + manifestBytes, config.maxDiskBytes(), logicalDiskCap, List.of(tierBytes[0], tierBytes[1], tierBytes[2]),
				index.isEmpty() ? null : index.firstKey(), index.isEmpty() ? null : index.lastKey() + width(2), lateRejected,
				budgetRejected, ioFailures, issueTrackingLimited);
	}

	private boolean write(Partition data) throws IOException {
		byte[] bytes = JSON.writeValueAsBytes(new PartitionFile(checksum(data), data));
		var next = usage(data, bytes.length);
		var old = index.get(data.startMs());
		if (next.disk() > partitionCap || usedBytes - (old == null ? 0 : old.disk()) + next.disk() > logicalDiskCap) return false;
		long removed = old == null ? 0 : old.series().stream().filter(key -> !next.series().contains(key) && series.get(key) == 1).count();
		long added = next.series().stream().filter(key -> !series.containsKey(key)).count();
		if (series.size() - removed + added > maxSeries) return false;
		for (int i = 0; i < 3; i++) {
			long previous = old == null ? 0 : old.tiers()[i];
			if (next.tiers()[i] > previous && tierBytes[i] - previous + next.tiers()[i] > config.tiers().get(i).maxBytes()) return false;
		}
		atomicWrite(file(data.startMs()), bytes);
		updateIndex(data.startMs(), next);
		return true;
	}

	private Usage usage(Partition data, long disk) throws IOException {
		long[] weights = new long[3];
		var streams = new HashSet<Stream>();
		long due = Long.MAX_VALUE;
		for (int i = 0; i < 3; i++) {
			var rows = data.rows(i);
			weights[i] = rows.isEmpty() ? 0 : JSON.writeValueAsBytes(rows).length;
			for (Row row : rows) {
				due = Math.min(due, cleanupAt(row.startMs(), i));
				if (maxSeries != Integer.MAX_VALUE) for (var count : row.counts())
					streams.add(new Stream(row.nodeId(), count.series().metric()));
			}
		}
		return new Usage(disk, weights, due, streams);
	}

	private void updateIndex(long start, Usage next) {
		Usage old = next == null ? index.remove(start) : index.put(start, next);
		if (old != null) old.series().forEach(key -> series.computeIfPresent(key, (ignored, count) -> count == 1 ? null : count - 1));
		if (next != null) next.series().forEach(key -> series.merge(key, 1, Integer::sum));
		usedBytes += (next == null ? 0 : next.disk()) - (old == null ? 0 : old.disk());
		for (int i = 0; i < 3; i++) tierBytes[i] += (next == null ? 0 : next.tiers()[i]) - (old == null ? 0 : old.tiers()[i]);
	}

	private Path file(long start) { return directory.resolve(start + SUFFIX); }

	private Partition read(long start) throws IOException {
		Path source = file(start);
		if (Files.size(source) > partitionCap) throw new IOException("Traffic trend partition exceeds the configured size limit");
		var stored = JSON.readValue(source.toFile(), PartitionFile.class);
		var partition = stored == null ? null : stored.partition();
		if (partition == null || partition.startMs() != start || partition.fine() == null || partition.middle() == null
				|| partition.coarse() == null || stored.crc32c() != checksum(partition)) {
			throw new IOException("Invalid traffic trend partition");
		}
		return partition;
	}

	private static long checksum(Partition data) throws IOException {
		var crc = new CRC32C();
		crc.update(JSON.writeValueAsBytes(data));
		return crc.getValue();
	}

	private void atomicWrite(Path target, byte[] bytes) throws IOException {
		try (var channel = FileChannel.open(pending, CREATE, TRUNCATE_EXISTING, WRITE)) {
			var buffer = ByteBuffer.wrap(bytes);
			while (buffer.hasRemaining()) channel.write(buffer);
			channel.force(true);
		}
		Files.move(pending, target, ATOMIC_MOVE, REPLACE_EXISTING);
	}

	private void requireOpen() throws IOException { if (closed) throw new IOException("Traffic trend store is closed"); }
	synchronized long budgetRejections() { return budgetRejected; }
	synchronized int seriesCount() { return series.size(); }
	synchronized java.util.Set<String> retainedSources(Metric metric) {
		return series.keySet().stream().filter(key -> key.metric() == metric).map(Stream::nodeId).collect(java.util.stream.Collectors.toSet());
	}

	synchronized com.approok.core.traffic.ResourcePerformanceCounters.Identity retainedResource(String source, Metric metric) throws IOException {
		requireOpen();
		var key = new Stream(source, metric);
		if (!series.containsKey(key)) return null;
		for (var partition : index.descendingMap().entrySet()) {
			if (!partition.getValue().series().contains(key)) continue;
			for (var row : read(partition.getKey()).coarse()) {
				if (!source.equals(row.nodeId())) continue;
				for (var count : row.counts()) {
					if (count.series().metric() == metric && count.series().resource() != null) return count.series().resource();
				}
			}
		}
		return null;
	}

	@Override public synchronized void close() throws IOException {
		closed = true;
		try { lock.release(); } finally { owner.close(); }
	}

	private static Map<Key, Row> byKey(List<Row> rows) {
		var values = new HashMap<Key, Row>();
		for (Row row : rows) values.put(row.key(), row);
		return values;
	}

	private static List<Row> sorted(Map<Key, Row> rows) {
		return rows.values().stream().sorted(Comparator.comparingLong(Row::startMs).thenComparing(Row::nodeId)).toList();
	}

	/**
	 * Records the persisted traffic format and time resolutions for a cluster.
	 */
	record Manifest(int format, String clusterName, int allowedLatenessSeconds, List<Integer> resolutions) {}
	/**
	 * Pairs a persisted partition with its integrity checksum.
	 */
	record PartitionFile(long crc32c, Partition partition) {}
	/**
	 * Identifies a bucket contributed by one node.
	 */
	private record Key(long startMs, String nodeId) {}
	/**
	 * Identifies a reported gap or failure by node, interval, and reason.
	 */
	private record IssueKey(long startMs, String nodeId, String reason) {}
	/**
	 * Tracks whether an issue revision is still visible to queries.
	 */
	private record IssueRevision(long revision, boolean visible) {}
	/**
	 * Identifies a metric series from one reporting node.
	 */
	private record Stream(String nodeId, Metric metric) {}
	/**
	 * Tracks bytes and series in use across the retained tiers.
	 */
	private record Usage(long disk, long[] tiers, long cleanupAt, java.util.Set<Stream> series) {}
	/**
	 * Holds one node's versioned measurements and coverage for a traffic bucket.
	 */
	record Row(long startMs, String nodeId, long revision, long coveredMs, boolean partial, List<Count> counts) {
		Key key() { return new Key(startMs, nodeId); }
	}
	/**
	 * Keeps traffic rows grouped by resolution for one storage partition.
	 */
	record Partition(long startMs, List<Row> fine, List<Row> middle, List<Row> coarse) {
		List<Row> rows(int tier) { return switch (tier) { case 0 -> fine; case 1 -> middle; default -> coarse; }; }
	}
	/**
	 * Returns the contributing node rows and coverage status for one time bucket.
	 */
	record Point(long startMs, long endMs, boolean finalized, String status, List<Row> sources) {}
	/**
	 * Marks a node interval affected by a collection or storage failure.
	 */
	record Impact(long fromMs, long toMs, String nodeId, String reason) {}
	/**
	 * Summarizes traffic history disk usage and retained coverage.
	 */
	record Health(long usedBytes, long limitBytes, long partitionDataLimitBytes, List<Long> tierUsedBytes, Long partitionFromMs,
			Long partitionToMs, long lateRejected, long budgetRejected, long ioFailures, boolean impactTrackingLimited) {}
	/**
	 * Returns the traffic points and collection limits that affect their coverage.
	 */
	record Query(int resolutionSeconds, String coverageScope, long lateRejected, long budgetRejected, long ioFailures,
			List<Point> buckets, List<Impact> impacts, boolean impactTrackingLimited) {}
}
