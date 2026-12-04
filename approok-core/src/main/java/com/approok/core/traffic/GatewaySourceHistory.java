package com.approok.core.traffic;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import com.approok.core.telemetry.GatewayUniqueIpConfig;

/**
 * Counts distinct gateway source addresses with bounded sketches for calendar days and months.
 * Poll {@link #report(String)} to read retained sketches and their coverage. The snapshots carry
 * aggregate registers that compatible peers can merge.
 */
public final class GatewaySourceHistory {
	/**
	 * The format version carried in reports for sketch compatibility checks.
	 */
	public static final int FORMAT = 1;
	/**
	 * Maximum encoded size of a gateway source history response in bytes.
	 */
	public static final int MAX_REPORT_BYTES = 640 * 1024;
	private static final String HMAC = "HmacSHA256";
	private static final byte[] PROFILE_LABEL = "approok.gateway.epoch-check.v1".getBytes(StandardCharsets.US_ASCII);

	/**
	 * Selects the calendar interval over which source addresses are counted.
	 */
	public enum Grain {
		/**
		 * One local calendar day in the configured time zone.
		 */
		DAILY,
		/**
		 * One local calendar month in the configured time zone.
		 */
		MONTHLY;

		/**
		 * Checks whether this calendar interval is collected.
		 *
		 * @param config the configuration to apply
		 * @return whether the configured history includes this interval
		 */
		public boolean enabled(GatewayUniqueIpConfig config) {
			return this == DAILY ? config.dailyEnabled() : config.monthlyEnabled();
		}

		/**
		 * Reads the number of periods kept at this resolution.
		 *
		 * @param config the configuration to apply
		 * @return the retention limit in periods
		 */
		public int retention(GatewayUniqueIpConfig config) {
			return this == DAILY ? config.dailyRetention() : config.monthlyRetention();
		}
	}

	/**
	 * All timestamps are epoch milliseconds. Periods use the configured calendar and half-open
	 * bounds.
	 *
	 * @param grain the requested time bucket granularity
	 * @param id the identifier of the resource
	 * @param month the calendar month to query
	 * @param fromMs the beginning of the interval in epoch milliseconds
	 * @param toMs the end of the interval in epoch milliseconds
	 */
	public record Period(Grain grain, String id, String month, long fromMs, long toMs) {
		/**
		 * Finds the day or month containing the supplied time, or an earlier period at that resolution.
		 *
		 * @param zone the time zone defining calendar boundaries
		 * @param previous the number of periods to move back from the one containing {@code now}
		 * @param grain the requested time bucket granularity
		 * @param now the time at which to evaluate the window, in epoch milliseconds
		 * @return the selected half-open calendar period
		 */
		public static Period containing(Grain grain, long now, ZoneId zone, int previous) {
			var day = Instant.ofEpochMilli(now).atZone(zone).toLocalDate();
			return grain == Grain.DAILY ? parse(grain, day.minusDays(previous).toString(), zone)
					: parse(grain, YearMonth.from(day).minusMonths(previous).toString(), zone);
		}

		/**
		 * Parses a day or month identifier and computes its local calendar boundaries in epoch
		 * milliseconds.
		 *
		 * @param id {@code YYYY-MM-DD} for days or {@code YYYY-MM} for months
		 * @param zone the time zone defining calendar boundaries
		 * @param grain the requested time bucket granularity
		 * @return the parsed half-open calendar period
		 * @throws IllegalArgumentException if the identifier does not match the selected format
		 */
		public static Period parse(Grain grain, String id, ZoneId zone) {
			LocalDate from;
			LocalDate to;
			if (grain == Grain.DAILY) {
				if (id == null || !id.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) throw new IllegalArgumentException("Expected YYYY-MM-DD");
				from = LocalDate.parse(id);
				to = from.plusDays(1);
			} else {
				if (id == null || !id.matches("[0-9]{4}-[0-9]{2}")) throw new IllegalArgumentException("Expected YYYY-MM");
				var month = YearMonth.parse(id);
				from = month.atDay(1);
				to = month.plusMonths(1).atDay(1);
			}
			return new Period(grain, id, YearMonth.from(from).toString(), from.atStartOfDay(zone).toInstant().toEpochMilli(),
					to.atStartOfDay(zone).toInstant().toEpochMilli());
		}
	}

	/**
	 * Internal keyed compatibility tag is for the epoch itself, with no address input.
	 *
	 * @param format the configured output format
	 * @param timeZone the time zone used to close calendar-based buckets
	 * @param precision the precision used for distinct-count estimates
	 * @param month the calendar month to query
	 * @param epochTag the identifier for the sketch compatibility epoch
	 */
	public record Profile(int format, String timeZone, int precision, String month, String epochTag) {}
	/**
	 * Groups a calendar period's sketch and compatibility data with its observed coverage.
	 *
	 * @param period the day or month summarized by the entry
	 * @param profile the encoding and compatibility details for the sketch
	 * @param coveredFromMs the start of observed coverage in epoch milliseconds, inclusive
	 * @param coveredToMs the end of observed coverage in epoch milliseconds, exclusive
	 * @param missingPeer whether any counted request lacked a source address
	 * @param registers the dense sketch registers
	 */
	public record Entry(Period period, Profile profile, long coveredFromMs, long coveredToMs,
			boolean missingPeer, byte[] registers) {}
	/**
	 * Contains retained address sketches and the enabled calendar periods for one gateway.
	 *
	 * @param nodeId the node identifier
	 * @param gatewayId the identifier of the gateway
	 * @param dailyEnabled whether daily estimates are enabled
	 * @param monthlyEnabled whether monthly estimates are enabled
	 * @param entries the number of entries held by the resource
	 */
	public record Report(String nodeId, String gatewayId, boolean dailyEnabled, boolean monthlyEnabled, List<Entry> entries) {}

	private final GatewayUniqueIpConfig config;
	private final Clock clock;
	private final ZoneId zone;
	private final String gatewayId;
	private final String cluster;
	private final Mac master;
	private final Map<Period, Counter> counters = new HashMap<>();
	private final Map<String, Epoch> epochs = new HashMap<>();
	private long startedAt = Long.MIN_VALUE;
	private long stoppedAt = Long.MAX_VALUE;
	private Period day;
	private Period month;
	private long latestTime = Long.MIN_VALUE;

	/**
	 * Opens a collector when gateway source history is enabled. The configured file must be readable
	 * and contain exactly 32 bytes of key material.
	 *
	 * @param cluster the cluster identity used to keep sketches compatible within a cluster
	 * @param fallbackGatewayId the gateway identifier to use if the configuration omits one
	 * @param config the configuration to apply
	 * @param clock the clock used to assign observations to calendar periods
	 * @return the collector, or {@code null} when history is disabled
	 * @throws IllegalArgumentException if history is enabled without a key file
	 * @throws IllegalStateException if the required key file cannot be read or has the wrong length
	 */
	public static GatewaySourceHistory open(GatewayUniqueIpConfig config, Clock clock, String cluster, String fallbackGatewayId) {
		if (config == null || !config.enabled()) return null;
		if (config.keyFile() == null) throw new IllegalArgumentException("telemetryConfig.gatewayUniqueIp.keyFile is required on Gateway nodes");
		byte[] key = null;
		try (var input = Files.newInputStream(Path.of(config.keyFile()))) {
			key = input.readNBytes(33);
			if (key.length != 32) throw new IOException();
			return new GatewaySourceHistory(config, clock, cluster, fallbackGatewayId, key);
		} catch (IOException | RuntimeException invalid) {
			throw new IllegalStateException("Gateway unique IP key file must be readable and contain exactly 32 random bytes");
		} finally {
			if (key != null) Arrays.fill(key, (byte) 0);
		}
	}

	GatewaySourceHistory(GatewayUniqueIpConfig config, Clock clock, String cluster, String fallbackGatewayId, byte[] key) {
		this.config = config;
		this.clock = clock;
		this.zone = config.zone();
		this.cluster = cluster;
		this.gatewayId = config.gatewayId() == null ? fallbackGatewayId : config.gatewayId();
		this.master = mac(key);
	}

	/**
	 * Starts tracking coverage on the first call. Later calls preserve the original start time.
	 */
	public synchronized void start() {
		if (startedAt == Long.MIN_VALUE) startedAt = clock.millis();
	}

	/**
	 * Ends coverage and stops counting new requests.
	 */
	public synchronized void stop() {
		stoppedAt = Math.max(latestTime, clock.millis());
	}

	void record(InetAddress peer) {
		recordPeer(new Peer(peer));
	}

	synchronized void recordPeer(Peer peer) {
		if (stoppedAt != Long.MAX_VALUE) return;
		start();
		long now = updateTime();
		if (day == null || day.toMs() <= now) {
			day = Period.containing(Grain.DAILY, now, zone, 0);
			month = Period.containing(Grain.MONTHLY, now, zone, 0);
			prune(now);
		}
		boolean missing = peer.address == null;
		if (!missing && !month.month().equals(peer.month)) {
			peer.hash = addressHash(peer.address, epoch(month.month()).mac());
			peer.month = month.month();
		}
		if (config.dailyEnabled()) record(day, missing, peer.hash);
		if (config.monthlyEnabled()) record(month, missing, peer.hash);
	}

	// A connection retains only its current calendar fingerprint alongside its socket address.
	/**
	 * Keeps the peer address and its fingerprint for the current calendar epoch.
	 */
	static final class Peer {
		private final InetAddress address;
		private String month;
		private long hash;

		Peer(InetAddress address) { this.address = address; }
	}

	private void record(Period period, boolean missing, long hash) {
		var counter = counters.computeIfAbsent(period, ignored -> new Counter(1 << config.precision()));
		if (missing) counter.missingPeer = true;
		else DenseHyperLogLog.add(counter.registers, config.precision(), hash);
	}

	/**
	 * Returns the enabled periods that overlap the collector's lifetime. Register arrays in the
	 * report are independent of the collector.
	 *
	 * @param nodeId the node identifier
	 * @return the node's retained sketches and their coverage
	 */
	public synchronized Report report(String nodeId) {
		var entries = new ArrayList<Entry>();
		if (startedAt != Long.MIN_VALUE) {
			long now = updateTime();
			prune(now);
			long through = Math.min(now, stoppedAt);
			for (var grain : Grain.values()) {
				if (!grain.enabled(config)) continue;
				for (int age = 0; age < grain.retention(config); age++) {
					var period = Period.containing(grain, now, zone, age);
					long from = Math.max(period.fromMs(), startedAt);
					long to = Math.min(period.toMs(), through);
					if (from >= period.toMs() || from > to) continue;
					var counter = counters.get(period);
					var profile = epoch(period.month()).profile();
					entries.add(new Entry(period, profile, from, to, counter != null && counter.missingPeer,
							counter == null ? new byte[1 << config.precision()] : counter.registers.clone()));
				}
			}
		}
		return new Report(nodeId, gatewayId, config.dailyEnabled(), config.monthlyEnabled(), entries);
	}

	private long updateTime() { return latestTime = Math.max(latestTime, clock.millis()); }

	private void prune(long now) {
		long firstDay = Period.containing(Grain.DAILY, now, zone, config.dailyRetention() - 1).fromMs();
		long firstMonth = Period.containing(Grain.MONTHLY, now, zone, config.monthlyRetention() - 1).fromMs();
		counters.keySet().removeIf(period -> period.fromMs() < (period.grain() == Grain.DAILY ? firstDay : firstMonth));
		var lowest = Instant.ofEpochMilli(Math.min(config.dailyEnabled() ? firstDay : now, config.monthlyEnabled() ? firstMonth : now));
		String oldest = YearMonth.from(lowest.atZone(zone)).toString();
		epochs.keySet().removeIf(value -> value.compareTo(oldest) < 0);
	}

	private Epoch epoch(String month) {
		return epochs.computeIfAbsent(month, value -> {
			byte[] domain = ("approok.gateway.source.v1\0" + cluster + "\0" + value).getBytes(StandardCharsets.UTF_8);
			byte[] key = master.doFinal(domain);
			try {
				var epochMac = mac(key);
				String tag = HexFormat.of().formatHex(epochMac.doFinal(PROFILE_LABEL), 0, 16);
				return new Epoch(new Profile(FORMAT, config.timeZone(), config.precision(), value, tag), epochMac);
			} finally { Arrays.fill(key, (byte) 0); }
		});
	}

	private static long addressHash(InetAddress peer, Mac mac) {
		byte[] address = peer.getAddress();
		if (address.length == 16 && Arrays.equals(address, 0, 12, IPV4_MAPPED_PREFIX, 0, 12)) {
			address = Arrays.copyOfRange(address, 12, 16);
		}
		mac.update((byte) address.length);
		return ByteBuffer.wrap(mac.doFinal(address)).getLong();
	}

	private static final byte[] IPV4_MAPPED_PREFIX = {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, -1, -1};

	private static Mac mac(byte[] key) {
		try {
			var mac = Mac.getInstance(HMAC);
			mac.init(new SecretKeySpec(key, HMAC));
			return mac;
		} catch (GeneralSecurityException unavailable) { throw new IllegalStateException("HmacSHA256 is unavailable"); }
	}

	/**
	 * Builds the cluster topic used to request this gateway's source history.
	 *
	 * @param nodeId the node identifier
	 * @return the topic for this node
	 */
	public static String topic(String nodeId) { return nodeId + "-gateway-source-history"; }

	/**
	 * Combines a calendar epoch's compatibility profile and address hasher.
	 */
	private record Epoch(Profile profile, Mac mac) {}
	/**
	 * Holds a calendar period's sketch registers and missing-peer flag.
	 */
	private static final class Counter {
		private final byte[] registers;
		private boolean missingPeer;
		private Counter(int size) { registers = new byte[size]; }
	}
}
