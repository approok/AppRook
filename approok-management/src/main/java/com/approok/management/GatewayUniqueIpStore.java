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
import java.time.ZoneId;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import com.approok.core.telemetry.GatewayUniqueIpConfig;
import com.approok.core.traffic.DenseHyperLogLog;
import com.approok.core.traffic.GatewaySourceHistory;
import com.approok.core.traffic.GatewaySourceHistory.Entry;
import com.approok.core.traffic.GatewaySourceHistory.Grain;
import com.approok.core.traffic.GatewaySourceHistory.Period;
import com.approok.core.traffic.GatewaySourceHistory.Profile;
import com.approok.core.traffic.GatewaySourceHistory.Report;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Single-owner atomic checkpoint of dense per-Gateway sketches and their coverage. */
final class GatewayUniqueIpStore implements AutoCloseable {
	private static final ObjectMapper JSON = new ObjectMapper();
	private final GatewayUniqueIpConfig config;
	private final String cluster;
	private final Path checkpoint;
	private final Path pending;
	private final FileChannel owner;
	private final int checkpointBudget;
	private Map<Key, Row> rows = Map.of();
	private long checkpointBytes;
	private boolean closed;

	GatewayUniqueIpStore(GatewayUniqueIpConfig config, String cluster) throws IOException {
		this.config = config;
		this.cluster = cluster;
		if (config.directory() == null) throw new IllegalArgumentException("telemetryConfig.gatewayUniqueIp.directory is required on Management");
		Path dir = Files.createDirectories(Path.of(config.directory()).toAbsolutePath().normalize());
		checkpoint = dir.resolve("gateway-unique-ip.json");
		pending = dir.resolve("gateway-unique-ip.pending");
		// A replacement must fit next to the last durable checkpoint.
		checkpointBudget = (config.maxDiskBytes() - 1_024) / 2;
		owner = FileChannel.open(dir.resolve("gateway-unique-ip.lock"), CREATE, WRITE);
		try {
			if (owner.tryLock() == null) throw new IOException("Gateway unique IP checkpoint already has an owner");
			Files.deleteIfExists(pending);
			if (Files.exists(checkpoint)) load();
			else write(rows);
		} catch (IOException | RuntimeException failure) {
			try { owner.close(); } catch (IOException cleanup) { failure.addSuppressed(cleanup); }
			if (failure instanceof OverlappingFileLockException) throw new IOException("Gateway unique IP checkpoint already has an owner");
			throw failure;
		}
	}

	private void load() throws IOException {
		checkpointBytes = Files.size(checkpoint);
		if (checkpointBytes > checkpointBudget) throw new IOException("Gateway unique IP checkpoint exceeds the disk budget");
		Checkpoint saved;
		try { saved = JSON.readValue(checkpoint.toFile(), Checkpoint.class); }
		catch (IOException invalid) { throw new IOException("Gateway unique IP checkpoint could not be read"); }
		if (saved == null || saved.version() != GatewaySourceHistory.FORMAT || !cluster.equals(saved.cluster()) || saved.rows() == null) {
			throw new IOException("Gateway unique IP checkpoint has a different cluster or format");
		}
		var loaded = new HashMap<Key, Row>();
		for (var row : saved.rows()) {
			if (row == null || !GatewayUniqueIpConfig.validId(row.gatewayId()) || !GatewayUniqueIpConfig.validId(row.nodeId())
					|| !validEntry(row.entry()) || loaded.put(key(row), row) != null) {
				throw new IOException("Invalid Gateway unique IP checkpoint row");
			}
		}
		rows = Map.copyOf(loaded);
	}

	synchronized void ingest(List<Report> reports, long now) throws IOException {
		if (closed) throw new IOException("Gateway unique IP checkpoint is closed");
		var retained = new HashMap<>(rows);
		boolean expired = retained.values().removeIf(row -> expired(row.entry().period(), now));
		var next = new HashMap<>(retained);
		for (var report : reports) {
			for (var entry : report.entries()) {
				if (expired(entry.period(), now)) continue;
				var row = new Row(report.gatewayId(), report.nodeId(), entry);
				next.merge(key(row), row, GatewayUniqueIpStore::merge);
			}
		}
		if (next.equals(rows)) return;
		try { write(next); }
		catch (BudgetExceeded limited) {
			if (expired) {
				write(retained);
				rows = Map.copyOf(retained);
			}
			throw limited;
		}
		rows = Map.copyOf(next);
	}

	private boolean expired(Period period, long now) {
		// Retain mismatched-zone observations through their local calendar retention for conflict reporting.
		long first = Period.containing(period.grain(), now, config.zone(), period.grain().retention(config) - 1).fromMs();
		return period.toMs() <= first;
	}

	private void write(Map<Key, Row> next) throws IOException {
		long registerBytes = 0;
		for (var row : next.values()) {
			registerBytes += row.entry().registers().length;
			if (registerBytes > checkpointBudget) throw new BudgetExceeded();
		}
		byte[] data = JSON.writeValueAsBytes(new Checkpoint(GatewaySourceHistory.FORMAT, cluster, List.copyOf(next.values())));
		if (data.length > checkpointBudget) throw new BudgetExceeded();
		try {
			try (var file = FileChannel.open(pending, CREATE, TRUNCATE_EXISTING, WRITE)) {
				var buffer = ByteBuffer.wrap(data);
				while (buffer.hasRemaining()) file.write(buffer);
				file.force(true);
			}
			Files.move(pending, checkpoint, ATOMIC_MOVE, REPLACE_EXISTING);
			checkpointBytes = data.length;
		} finally { Files.deleteIfExists(pending); }
	}

	synchronized Health health() {
		long first = Long.MAX_VALUE;
		long last = Long.MIN_VALUE;
		for (var row : rows.values()) {
			first = Math.min(first, row.entry().coveredFromMs());
			last = Math.max(last, row.entry().coveredToMs());
		}
		return new Health(checkpointBytes, config.maxDiskBytes(), checkpointBudget, rows.isEmpty() ? null : first, rows.isEmpty() ? null : last);
	}

	private static Row merge(Row old, Row current) {
		Entry before = old.entry();
		Entry after = current.entry();
		var registers = before.registers().clone();
		DenseHyperLogLog.merge(registers, after.registers());
		long start = Math.min(before.coveredFromMs(), after.coveredFromMs());
		long end = Math.max(before.coveredToMs(), after.coveredToMs());
		boolean missing = before.missingPeer() || after.missingPeer();
		if (start == before.coveredFromMs() && end == before.coveredToMs() && missing == before.missingPeer()
				&& java.util.Arrays.equals(registers, before.registers())) return old;
		return new Row(old.gatewayId(), old.nodeId(), new Entry(before.period(), before.profile(), start, end, missing, registers));
	}

	synchronized List<Row> forPeriod(Period period, String gatewayId) {
		return rows.values().stream().filter(row -> (gatewayId == null || gatewayId.equals(row.gatewayId()))
				&& row.entry().period().grain() == period.grain()
				&& row.entry().period().fromMs() < period.toMs() && row.entry().period().toMs() > period.fromMs()).toList();
	}

	synchronized Map<String, String> gatewayNodes() {
		var latest = new HashMap<String, Row>();
		for (var row : rows.values()) latest.merge(row.gatewayId(), row,
				(a, b) -> a.entry().coveredToMs() >= b.entry().coveredToMs() ? a : b);
		var nodes = new HashMap<String, String>();
		latest.forEach((id, row) -> nodes.put(id, row.nodeId()));
		return nodes;
	}

	static boolean validReport(Report report, String nodeId) {
		if (report == null || !nodeId.equals(report.nodeId()) || !GatewayUniqueIpConfig.validId(report.gatewayId())
				|| report.entries() == null || report.entries().size() > 114) return false;
		var periods = new HashSet<Period>();
		for (var entry : report.entries()) {
			if (!validEntry(entry) || !periods.add(entry.period())
					|| !(entry.period().grain() == Grain.DAILY ? report.dailyEnabled() : report.monthlyEnabled())) return false;
		}
		return true;
	}

	private static boolean validEntry(Entry entry) {
		if (entry == null || entry.period() == null || entry.profile() == null) return false;
		var period = entry.period();
		var profile = entry.profile();
		if (period.grain() == null || period.month() == null || !period.month().equals(profile.month())
				|| profile.format() != GatewaySourceHistory.FORMAT || profile.epochTag() == null
				|| !profile.epochTag().matches("[0-9a-f]{32}") || profile.timeZone() == null
				|| entry.coveredFromMs() < period.fromMs() || entry.coveredFromMs() >= period.toMs()
				|| entry.coveredToMs() > period.toMs() || entry.coveredToMs() < entry.coveredFromMs()
				|| !DenseHyperLogLog.valid(entry.registers(), profile.precision())) return false;
		try { return period.equals(Period.parse(period.grain(), period.id(), ZoneId.of(profile.timeZone()))); }
		catch (RuntimeException invalid) { return false; }
	}

	private static Key key(Row row) { return new Key(row.gatewayId(), row.nodeId(), row.entry().period(), row.entry().profile()); }

	@Override public synchronized void close() throws IOException {
		if (closed) return;
		closed = true;
		owner.close();
	}

	/**
	 * Signals that a gateway checkpoint would exceed its disk budget.
	 */
	static final class BudgetExceeded extends IOException {}
	/**
	 * Reports checkpoint disk usage and the time bounds retained by the store.
	 */
	record Health(long usedBytes, long limitBytes, long checkpointLimitBytes, Long coveredFromMs, Long coveredToMs) {}
	/**
	 * Identifies the gateway and node that contributed a retained sketch.
	 */
	record Row(String gatewayId, String nodeId, Entry entry) {}
	/**
	 * Identifies a sketch by its source, time period, and compatibility profile.
	 */
	private record Key(String gatewayId, String nodeId, Period period, Profile profile) {}
	/**
	 * Stores the versioned snapshot of gateway sketches for one cluster.
	 */
	private record Checkpoint(int version, String cluster, List<Row> rows) {}
}
