package com.approok.core.traffic;

import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.LongSupplier;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.telemetry.TelemetryConfig.LiveTraffic;
import com.approok.core.telemetry.TrendConfig;

/** Bounded per-runtime traffic counters. Peer reports contain only node IDs and aggregates. */
public final class TrafficDiagnostics {
	/**
	 * The default live traffic window in seconds.
	 */
	public static final int WINDOW_SECONDS = LiveTraffic.DEFAULT_WINDOW_SECONDS;
	/**
	 * The source group used for private addresses.
	 */
	public static final String PRIVATE = "PRIVATE";
	/**
	 * The source group used when a country cannot be resolved.
	 */
	public static final String UNKNOWN = "UNKNOWN";
	/**
	 * Maximum encoded size of a live traffic report in bytes.
	 */
	public static final int MAX_REPORT_BYTES = 1024 * 1024;
	/**
	 * The error code for a report that exceeds the transport limit.
	 */
	public static final String REPORT_TOO_LARGE = "traffic_report_too_large";

	private final LiveTraffic config;
	private final LongSupplier clock;
	private final int bucketCount;
	private final long bucketNanos;
	private final TrafficTrendCounters trends;
	private final ConcurrentHashMap<Edge, LinkCounter> edges = new ConcurrentHashMap<>();
	private final Object edgeAdmission = new Object();
	private volatile long nextExpiry = Long.MAX_VALUE;
	private volatile long droppedEdge = Long.MIN_VALUE;
	private volatile GatewayIngress ingress;

	/**
	 * Starts live traffic counters with the default rolling window and limits.
	 */
	public TrafficDiagnostics() {
		this(LiveTraffic.defaults());
	}

	/**
	 * Starts counters with the effective node settings.
	 *
	 * @param config the configuration to apply
	 */
	public TrafficDiagnostics(LiveTraffic config) {
		this(config, null);
	}

	/**
	 * Starts the live counters and, when enabled, the independent UTC trend counters.
	 *
	 * @param config the configuration to apply
	 * @param trendConfig the settings for historical traffic trends
	 */
	public TrafficDiagnostics(LiveTraffic config, TrendConfig trendConfig) {
		this(System::nanoTime, config, trendConfig);
	}

	TrafficDiagnostics(LongSupplier clock, LiveTraffic config) {
		this(clock, config, null);
	}

	private TrafficDiagnostics(LongSupplier clock, LiveTraffic config, TrendConfig trendConfig) {
		this.config = Objects.requireNonNull(config);
		this.clock = clock;
		bucketCount = config.windowSeconds() / config.bucketSeconds();
		bucketNanos = TimeUnit.SECONDS.toNanos(config.bucketSeconds());
		trends = trendConfig == null || !trendConfig.enabled() ? null : new TrafficTrendCounters(trendConfig);
	}

	/** {@return the settings used by this runtime} */
	public LiveTraffic config() { return config; }

	/** {@return the optional process-local trend counters} */
	public TrafficTrendCounters trends() { return trends; }

	/**
	 * Builds the cluster topic used to inspect live traffic on a node.
	 *
	 * @param nodeId the node identifier
	 * @return the node's live traffic topic
	 */
	public static String topic(String nodeId) {
		return nodeId + "-traffic-inspection";
	}

	/** Units are requests, messages, or bytes, respectively. */
	public enum Protocol {
		/**
		 * HTTP request counts.
		 */
		HTTP,
		/**
		 * Event bus message counts.
		 */
		EVENTBUS,
		/**
		 * TCP byte counts.
		 */
		TCP
	}
	/**
	 * Describes whether gateway source addresses can be mapped to countries.
	 */
	public enum CountryData {
		/**
		 * The gateway has no country lookup configured.
		 */
		NOT_CONFIGURED,
		/**
		 * The gateway has country lookup data.
		 */
		AVAILABLE,
		/**
		 * The configured country lookup data could not be loaded.
		 */
		UNAVAILABLE,
		/**
		 * The report does not specify country lookup availability.
		 */
		UNSPECIFIED
	}

	/**
	 * Records one directional cluster observation. Node IDs must come from the runtime.
	 *
	 * @param fromNodeId the identifier of the sending node
	 * @param toNodeId the identifier of the receiving node
	 * @param protocol the network protocol or traffic category
	 * @param amount the positive amount to add to the counter
	 */
	public void record(String fromNodeId, String toNodeId, Protocol protocol, long amount) {
		if (amount <= 0 || protocol == null || fromNodeId == null || toNodeId == null || fromNodeId.equals(toNodeId)) return;
		var edge = new Edge(fromNodeId, toNodeId, protocol);
		LinkCounter counter = edges.get(edge);
		if (trends != null) {
			trends.record(counter == null ? edge.trendSeries() : counter.series, amount);
		}
		if (counter != null && counter.add(amount)) return;

		synchronized (edgeAdmission) {
			counter = edges.get(edge);
			if (counter != null) {
				counter.add(amount);
				return;
			}
			long tick = currentTick();
			if (edges.size() >= config.maxEdges()) expireEdges(tick);
			if (edges.size() >= config.maxEdges()) {
				droppedEdge = tick;
				return;
			}
			counter = new LinkCounter(edge, tick, amount);
			edges.put(edge, counter);
			nextExpiry = Math.min(nextExpiry, tick + bucketCount);
		}
	}

	// Admission owns retirement. The earliest possible expiry only moves earlier when inserting a new series.
	private void expireEdges(long tick) {
		if (tick < nextExpiry) return;
		long earliest = Long.MAX_VALUE;
		for (var entry : edges.entrySet()) {
			long expires = entry.getValue().expiryOrRetire(tick);
			if (expires <= tick) edges.remove(entry.getKey(), entry.getValue());
			else earliest = Math.min(earliest, expires);
		}
		nextExpiry = earliest;
	}

	void recordGatewayTrend(TrafficTrendCounters.Series series) {
		if (trends != null) trends.record(series, 1);
	}

	/**
	 * Activates ingress sampling on a gateway runtime. The lookup runs locally on numeric peer
	 * addresses.
	 *
	 * @param lookup the function that maps a source address to a country code
	 * @param countryDataUnavailable whether country lookup data is unavailable
	 * @return the ingress collector installed for the gateway
	 */
	public GatewayIngress enableGateway(Function<InetAddress, String> lookup, boolean countryDataUnavailable) {
		return enableGateway(lookup, countryDataUnavailable ? CountryData.UNAVAILABLE : CountryData.AVAILABLE);
	}

	/**
	 * Activates ingress with the status of the local country data source.
	 *
	 * @param lookup the function that maps a source address to a country code
	 * @param countryData the availability of country lookup data
	 * @return the ingress collector installed for the gateway
	 */
	public GatewayIngress enableGateway(Function<InetAddress, String> lookup, CountryData countryData) {
		return enableGateway(lookup, countryData, null);
	}

	/**
	 * Activates ingress and its optional calendar address counters.
	 *
	 * @param lookup the function that maps a source address to a country code
	 * @param countryData the availability of country lookup data
	 * @param history the settings for the history collector
	 * @return the ingress collector installed for the gateway
	 */
	public synchronized GatewayIngress enableGateway(Function<InetAddress, String> lookup, CountryData countryData, GatewaySourceHistory history) {
		if (ingress == null) {
			ingress = new GatewayIngress(this, Objects.requireNonNull(lookup), Objects.requireNonNull(countryData), history);
		}
		return ingress;
	}

	/**
	 * {@return the gateway source history collector, or {@code null} when absent}
	 */
	public GatewaySourceHistory gatewaySourceHistory() {
		var gateway = ingress;
		return gateway == null ? null : gateway.sourceHistory();
	}

	/**
	 * Returns the local Gateway's country lookup state without its configured file.
	 *
	 * @return the state of the gateway's country lookup data
	 */
	public CountryData gatewayCountryData() {
		var gateway = ingress;
		return gateway == null ? null : gateway.countryData();
	}

	/**
	 * Returns this runtime's report for a cluster inspection.
	 *
	 * @param nodeId the node identifier
	 * @return this node's rolling traffic and optional gateway ingress report
	 */
	public Sample sample(String nodeId) {
		List<Link> links = new ArrayList<>();
		long tick = currentTick();
		if (tick >= nextExpiry) {
			synchronized (edgeAdmission) {
				expireEdges(tick);
			}
		}
		for (var entry : edges.entrySet()) {
			Edge edge = entry.getKey();
			long total = entry.getValue().total();
			if (total > 0) links.add(new Link(edge.fromNodeId(), edge.toNodeId(), edge.protocol(), total));
		}
		boolean linksTruncated = recent(droppedEdge, currentTick());
		GatewayIngress gateway = ingress;
		return new Sample(nodeId, links, linksTruncated, gateway == null ? null : gateway.sample(),
				config.windowSeconds(), config.bucketSeconds());
	}

	/**
	 * Encodes an inspection report, returning null when it exceeds the transport budget.
	 *
	 * @param nodeId the node identifier
	 * @return the serialized traffic report
	 */
	public Buffer encodeReport(String nodeId) {
		Buffer encoded = Json.encodeToBuffer(sample(nodeId));
		if (encoded.length() <= MAX_REPORT_BYTES) return encoded;
		encoded.release();
		return null;
	}

	/**
	 * Reports the node's live traffic window and optional gateway ingress breakdown.
	 *
	 * @param nodeId the node identifier
	 * @param links the observed links between nodes
	 * @param linksTruncated whether the link limit excluded any readings
	 * @param gatewayIngress the gateway's source breakdown, or {@code null} when not collected
	 * @param windowSeconds the duration of the rolling window in seconds
	 * @param bucketSeconds the width of each bucket in seconds
	 */
	public record Sample(String nodeId, List<Link> links, boolean linksTruncated, IngressReport gatewayIngress,
			Integer windowSeconds, Integer bucketSeconds) {
		/**
		 * Creates a traffic sample and supplies the default window and bucket widths if both are absent.
		 *
		 * @param nodeId the node identifier
		 * @param links the observed links between nodes
		 * @param linksTruncated whether the link limit excluded any readings
		 * @param gatewayIngress the gateway's source breakdown, or {@code null} when not collected
		 * @param windowSeconds the duration of the rolling window in seconds
		 * @param bucketSeconds the width of each bucket in seconds
		 */
		public Sample {
			if (windowSeconds == null && bucketSeconds == null) {
				windowSeconds = LiveTraffic.DEFAULT_WINDOW_SECONDS;
				bucketSeconds = LiveTraffic.DEFAULT_BUCKET_SECONDS;
			}
		}

		/**
		 * Creates a live traffic sample using the default window and bucket widths.
		 *
		 * @param nodeId the node identifier
		 * @param links the observed links between nodes
		 * @param linksTruncated whether the link limit excluded any readings
		 * @param gatewayIngress the gateway's source breakdown, or {@code null} when not collected
		 */
		public Sample(String nodeId, List<Link> links, boolean linksTruncated, IngressReport gatewayIngress) {
			this(nodeId, links, linksTruncated, gatewayIngress, null, null);
		}
	}
	/**
	 * Counts traffic in one direction between two nodes for a single protocol.
	 *
	 * @param fromNodeId the identifier of the sending node
	 * @param toNodeId the identifier of the receiving node
	 * @param protocol the network protocol or traffic category
	 * @param total the count recorded for the series
	 */
	public record Link(String fromNodeId, String toNodeId, Protocol protocol, long total) {}
	/**
	 * Groups gateway requests by source country and records any coverage limits.
	 *
	 * @param groups the source groups in the gateway report
	 * @param truncated whether capacity limits excluded data
	 * @param countryDataUnavailable whether country lookup data is unavailable
	 * @param countryData the availability of country lookup data
	 * @param addressUnavailable whether any request had an unavailable source address
	 */
	public record IngressReport(List<CountryGroup> groups, boolean truncated, boolean countryDataUnavailable,
			CountryData countryData, boolean addressUnavailable) {
		/**
		 * Creates a gateway report and derives country data status from the legacy flag when no explicit
		 * status is supplied.
		 *
		 * @param groups the source groups in the gateway report
		 * @param truncated whether capacity limits excluded data
		 * @param countryDataUnavailable whether country lookup data is unavailable
		 * @param countryData the availability of country lookup data
		 * @param addressUnavailable whether any request had an unavailable source address
		 */
		public IngressReport {
			if (countryData == null) countryData = countryDataUnavailable ? CountryData.UNAVAILABLE : CountryData.UNSPECIFIED;
		}

		/**
		 * Creates a gateway report using the legacy country data availability flag.
		 *
		 * @param groups the source groups in the gateway report
		 * @param truncated whether capacity limits excluded data
		 * @param countryDataUnavailable whether country lookup data is unavailable
		 */
		public IngressReport(List<CountryGroup> groups, boolean truncated, boolean countryDataUnavailable) {
			this(groups, truncated, countryDataUnavailable, null, false);
		}
	}
	/**
	 * Reports the request and distinct source counts for one country group.
	 *
	 * @param countryCode the country code associated with the source, when known
	 * @param uniqueIps the number of distinct source IP addresses in the group
	 * @param requests the number of requests
	 */
	public record CountryGroup(String countryCode, int uniqueIps, long requests) {}

	/**
	 * Identifies one direction and protocol for traffic between two nodes.
	 */
	private record Edge(String fromNodeId, String toNodeId, Protocol protocol) {
		TrafficTrendCounters.Series trendSeries() {
			var metric = switch (protocol) {
				case HTTP -> TrafficTrendCounters.Metric.HTTP;
				case EVENTBUS -> TrafficTrendCounters.Metric.EVENTBUS;
				case TCP -> TrafficTrendCounters.Metric.TCP;
			};
			return new TrafficTrendCounters.Series(metric, fromNodeId, toNodeId, null);
		}
	}

	/**
	 * Holds the rolling traffic buckets for one directional edge.
	 */
	private final class LinkCounter {
		private final Window window = newWindow();
		private final TrafficTrendCounters.Series series;
		private boolean retired;

		LinkCounter(Edge edge, long tick, long initialAmount) {
			series = trends == null ? null : edge.trendSeries();
			window.add(tick, initialAmount);
		}

		synchronized boolean add(long amount) {
			if (retired) return false;
			window.add(currentTick(), amount);
			return true;
		}

		synchronized long expiryOrRetire(long tick) {
			long expires = window.lastTick + bucketCount;
			if (expires <= tick) retired = true;
			return expires;
		}

		synchronized long total() {
			return retired ? 0 : window.total(currentTick());
		}
	}

	long currentTick() {
		return Math.floorDiv(clock.getAsLong(), bucketNanos);
	}

	boolean recent(long event, long now) {
		return recent(event, now, bucketCount);
	}

	Window newWindow() {
		return new Window(bucketCount);
	}

	private static boolean recent(long event, long now, int count) {
		return event != Long.MIN_VALUE && event > now - count && event <= now;
	}

	/**
	 * Accumulates observations in a rolling window backed by time buckets.
	 */
	static final class Window {
		private final long[] ticks;
		private final long[] counts;
		private long lastTick = Long.MIN_VALUE;

		Window(int count) {
			ticks = new long[count];
			counts = new long[count];
		}

		void add(long tick, long amount) {
			int index = Math.floorMod(tick, ticks.length);
			if (ticks[index] != tick) {
				ticks[index] = tick;
				counts[index] = 0;
			}
			counts[index] += amount;
			lastTick = tick;
		}

		long total(long tick) {
			long sum = 0;
			for (int i = 0; i < ticks.length; i++) {
				if (recent(ticks[i], tick, ticks.length)) sum += counts[i];
			}
			return sum;
		}
	}
}
