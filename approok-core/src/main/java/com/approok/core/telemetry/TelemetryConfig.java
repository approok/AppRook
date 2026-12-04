package com.approok.core.telemetry;

import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

/**
 * Versioned startup settings for node telemetry and Management retention.
 *
 * @param schemaVersion the format version of this configuration or report
 * @param producer the telemetry producer settings or data
 * @param events the per-event telemetry settings
 * @param liveTraffic the live traffic settings
 * @param trends the historical traffic settings
 * @param nodeResources the settings for JVM and host resource sampling
 * @param gatewayUniqueIp the settings for gateway source-address estimates
 * @param health the node health polling settings
 * @param resourceHistory the resource history settings
 * @param performance the performance history settings
 * @param infrastructureHistory the infrastructure history settings
 */
@JsonDeserialize(using = TelemetryConfig.Reader.class)
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic,
		TrendConfig trends, NodeResources nodeResources, GatewayUniqueIpConfig gatewayUniqueIp, Health health,
		ResourceHistoryConfig resourceHistory, PerformanceHistoryConfig performance, InfrastructureHistoryConfig infrastructureHistory) implements Serializable {

	/** The supported configuration schema. */
	public static final int VERSION = 1;

	/**
	 * Creates a configuration using the default live traffic settings.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events) {
		this(schemaVersion, producer, events, null, null);
	}

	/**
	 * Creates a configuration with no persisted trends.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 * @param liveTraffic the live traffic settings
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic) {
		this(schemaVersion, producer, events, liveTraffic, null);
	}

	/**
	 * Creates a configuration with node resource sampling disabled.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 * @param liveTraffic the live traffic settings
	 * @param trends the historical traffic settings
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic, TrendConfig trends) {
		this(schemaVersion, producer, events, liveTraffic, trends, null);
	}

	/**
	 * Creates a configuration with historical Gateway address estimates disabled.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 * @param liveTraffic the live traffic settings
	 * @param trends the historical traffic settings
	 * @param nodeResources the settings for JVM and host resource sampling
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic, TrendConfig trends,
			NodeResources nodeResources) {
		this(schemaVersion, producer, events, liveTraffic, trends, nodeResources, null);
	}

	/**
	 * Uses the default Management health settings.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 * @param liveTraffic the live traffic settings
	 * @param trends the historical traffic settings
	 * @param nodeResources the settings for JVM and host resource sampling
	 * @param gatewayUniqueIp the settings for gateway source-address estimates
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic, TrendConfig trends,
			NodeResources nodeResources, GatewayUniqueIpConfig gatewayUniqueIp) {
		this(schemaVersion, producer, events, liveTraffic, trends, nodeResources, gatewayUniqueIp, null);
	}

	/**
	 * Keeps resource history off for callers using the earlier configuration constructor.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 * @param liveTraffic the live traffic settings
	 * @param trends the historical traffic settings
	 * @param nodeResources the settings for JVM and host resource sampling
	 * @param gatewayUniqueIp the settings for gateway source-address estimates
	 * @param health the node health polling settings
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic, TrendConfig trends,
			NodeResources nodeResources, GatewayUniqueIpConfig gatewayUniqueIp, Health health) {
		this(schemaVersion, producer, events, liveTraffic, trends, nodeResources, gatewayUniqueIp, health, null);
	}

	/**
	 * Configures telemetry without performance or infrastructure history.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 * @param liveTraffic the live traffic settings
	 * @param trends the historical traffic settings
	 * @param nodeResources the settings for JVM and host resource sampling
	 * @param gatewayUniqueIp the settings for gateway source-address estimates
	 * @param health the node health polling settings
	 * @param resourceHistory the resource history settings
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic, TrendConfig trends,
			NodeResources nodeResources, GatewayUniqueIpConfig gatewayUniqueIp, Health health, ResourceHistoryConfig resourceHistory) {
		this(schemaVersion, producer, events, liveTraffic, trends, nodeResources, gatewayUniqueIp, health, resourceHistory, null);
	}

	/**
	 * Configures telemetry with optional performance history and without infrastructure history.
	 *
	 * @param schemaVersion the format version of this configuration or report
	 * @param producer the telemetry producer settings or data
	 * @param events the per-event telemetry settings
	 * @param liveTraffic the live traffic settings
	 * @param trends the historical traffic settings
	 * @param nodeResources the settings for JVM and host resource sampling
	 * @param gatewayUniqueIp the settings for gateway source-address estimates
	 * @param health the node health polling settings
	 * @param resourceHistory the resource history settings
	 * @param performance the performance history settings
	 */
	public TelemetryConfig(int schemaVersion, Producer producer, Events events, LiveTraffic liveTraffic, TrendConfig trends,
			NodeResources nodeResources, GatewayUniqueIpConfig gatewayUniqueIp, Health health, ResourceHistoryConfig resourceHistory,
			PerformanceHistoryConfig performance) {
		this(schemaVersion, producer, events, liveTraffic, trends, nodeResources, gatewayUniqueIp, health, resourceHistory, performance, null);
	}
	/**
	 * Bounds Management's independent health polling and recent node inventory.
	 *
	 * @param pollIntervalMs the polling interval in milliseconds
	 * @param staleAfterMs the age in milliseconds after which a sample is stale
	 * @param maxNodes the maximum number of nodes to poll
	 */
	public record Health(int pollIntervalMs, int staleAfterMs, int maxNodes) implements Serializable {
		public static final Health DEFAULT = new Health(5000, 20000, 64);

		/**
		 * Sets the polling limits and the age at which a node health sample becomes stale.
		 *
		 * @param pollIntervalMs the polling interval in milliseconds
		 * @param staleAfterMs the age in milliseconds after which a sample is stale
		 * @param maxNodes the maximum number of nodes to poll
		 * @throws IllegalArgumentException if a polling, staleness, or node limit is invalid
		 */
		public Health {
			if (pollIntervalMs < 500 || pollIntervalMs > 60000) {
				throw new IllegalArgumentException("telemetryConfig.health.pollIntervalMs must be between 500 and 60000");
			}
			if (staleAfterMs < Math.max(2500, 2 * pollIntervalMs) || staleAfterMs > 600000) {
				throw new IllegalArgumentException("telemetryConfig.health.staleAfterMs must cover two polls and at least 2500 ms, up to 600000 ms");
			}
			if (maxNodes < 1 || maxNodes > 256) {
				throw new IllegalArgumentException("telemetryConfig.health.maxNodes must be between 1 and 256");
			}
		}
	}

	/**
	 * Chooses the health polling settings for this runtime.
	 *
	 * @param config the configuration to apply
	 * @return the configured health policy or the defaults when absent
	 */
	public static Health effectiveHealth(TelemetryConfig config) {
		return config == null || config.health() == null ? Health.DEFAULT : config.health();
	}

	/** Validates the schema version for Java callers as well as JSON input. */
	public TelemetryConfig {
		if (schemaVersion != VERSION) {
			throw new IllegalArgumentException("telemetryConfig.schemaVersion must be " + VERSION + " (found " + schemaVersion + ")");
		}
	}

	/**
	 * Null fields inherit the legacy producer setting or the producer default.
	 *
	 * @param flushIntervalMs the interval between flushes in milliseconds
	 * @param flushBatchSize the number of records to group in a flush
	 * @param maxPoolSize the maximum number of pooled connections
	 * @param collectorAddress the destination address of the collector
	 * @param maxBatchBytes the maximum encoded size of one batch in bytes
	 * @param maxPendingBytes the byte limit for queued records
	 * @param enabledTypes the types of telemetry that the producer may publish
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Producer(Long flushIntervalMs, Integer flushBatchSize, Integer maxPoolSize, String collectorAddress,
			Long maxBatchBytes, Long maxPendingBytes, Set<WiTelemetryType> enabledTypes) implements Serializable {
		/** Validates the supplied producer overrides. */
		public Producer {
			if (flushIntervalMs != null && flushIntervalMs < 100) {
				throw new IllegalArgumentException("telemetryConfig.producer.flushIntervalMs must be at least 100");
			}
			positive(flushBatchSize, "telemetryConfig.producer.flushBatchSize");
			positive(maxPoolSize, "telemetryConfig.producer.maxPoolSize");
			positive(maxBatchBytes, "telemetryConfig.producer.maxBatchBytes");
			positive(maxPendingBytes, "telemetryConfig.producer.maxPendingBytes");
			if (collectorAddress != null && collectorAddress.isBlank()) {
				throw new IllegalArgumentException("telemetryConfig.producer.collectorAddress must not be blank");
			}
			if (enabledTypes != null) enabledTypes = Set.copyOf(enabledTypes);
		}
	}

	/**
	 * Null fields inherit the legacy Management setting or the retention default.
	 *
	 * @param retentionMs the retention period in milliseconds
	 * @param maxRecords the maximum number of records
	 * @param maxBytes the size limit in bytes
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record Events(Long retentionMs, Integer maxRecords, Long maxBytes) implements Serializable {
		/** Validates the supplied retention overrides. */
		public Events {
			positive(retentionMs, "telemetryConfig.events.retentionMs");
			positive(maxRecords, "telemetryConfig.events.maxRecords");
			positive(maxBytes, "telemetryConfig.events.maxBytes");
		}
	}

	/**
	 * Startup settings for each node's live counters and the optional Gateway country file.
	 *
	 * @param windowSeconds the duration of the rolling window in seconds
	 * @param bucketSeconds the width of each bucket in seconds
	 * @param maxAddresses the maximum number of addresses retained
	 * @param maxEdges the maximum number of tracked links
	 * @param countryFile the path to the country lookup file
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public record LiveTraffic(int windowSeconds, int bucketSeconds, int maxAddresses, int maxEdges, String countryFile)
			implements Serializable {
		public static final int DEFAULT_WINDOW_SECONDS = 300;
		public static final int DEFAULT_BUCKET_SECONDS = 5;
		public static final int DEFAULT_MAX_ADDRESSES = 16_384;
		public static final int DEFAULT_MAX_EDGES = 4_096;
		private static final int MAX_BUCKETS = 360;

		/** Validates the partition and bounds the number of counters and address entries. */
		public LiveTraffic {
			if (!validWindow(windowSeconds, bucketSeconds)) {
				throw new IllegalArgumentException("telemetryConfig.liveTraffic requires positive windowSeconds and bucketSeconds,"
						+ " with the window divisible into at most " + MAX_BUCKETS + " buckets");
			}
			if (maxAddresses < 1 || maxAddresses > 262_144) {
				throw new IllegalArgumentException("telemetryConfig.liveTraffic.maxAddresses must be between 1 and 262144");
			}
			if (maxEdges < 1 || maxEdges > 16_384) {
				throw new IllegalArgumentException("telemetryConfig.liveTraffic.maxEdges must be between 1 and 16384");
			}
			if (countryFile != null && countryFile.isBlank()) {
				throw new IllegalArgumentException("telemetryConfig.liveTraffic.countryFile must not be blank");
			}
		}

		/** {@return the compatible live traffic settings} */
		public static LiveTraffic defaults() {
			return new LiveTraffic(DEFAULT_WINDOW_SECONDS, DEFAULT_BUCKET_SECONDS, DEFAULT_MAX_ADDRESSES, DEFAULT_MAX_EDGES, null);
		}

		/**
		 * Checks the window metadata used by live traffic producers and report readers.
		 *
		 * @param windowSeconds the duration of the rolling window in seconds
		 * @param bucketSeconds the width of each bucket in seconds
		 * @return whether the window and bucket widths can be used together
		 */
		public static boolean validWindow(int windowSeconds, int bucketSeconds) {
			return bucketSeconds > 0 && windowSeconds >= bucketSeconds && windowSeconds % bucketSeconds == 0
					&& windowSeconds / bucketSeconds <= MAX_BUCKETS;
		}
	}

	/**
	 * Controls local resource sampling for responses to node health probes.
	 *
	 * @param jvmEnabled whether JVM resource readings are enabled
	 * @param environmentEnabled whether host resource readings are enabled
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 */
	public record NodeResources(boolean jvmEnabled, boolean environmentEnabled, int sampleIntervalMs) implements Serializable {
		public static final int DEFAULT_SAMPLE_INTERVAL_MS = 5000;

		/**
		 * Selects JVM and host readings with the default sample interval.
		 *
		 * @param jvmEnabled whether JVM resource readings are enabled
		 * @param environmentEnabled whether host resource readings are enabled
		 */
		public NodeResources(boolean jvmEnabled, boolean environmentEnabled) {
			this(jvmEnabled, environmentEnabled, DEFAULT_SAMPLE_INTERVAL_MS);
		}

		/**
		 * Selects the resource readings to collect and how often to sample them.
		 *
		 * @param jvmEnabled whether JVM resource readings are enabled
		 * @param environmentEnabled whether host resource readings are enabled
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @throws IllegalArgumentException if the sampling interval is out of range
		 */
		public NodeResources {
			if (sampleIntervalMs < 1_000) {
				throw new IllegalArgumentException("telemetryConfig.nodeResources.sampleIntervalMs must be at least 1000");
			}
		}
	}

	/**
	 * Reads a versioned section, rejecting values or fields unsupported by this version.
	 *
	 * @param source the input to read
	 * @return the parsed telemetry configuration
	 */
	public static TelemetryConfig of(JsonObject source) {
		return Json.decodeValue(source.encode(), TelemetryConfig.class);
	}

	/**
	 * Resolves a producer configuration without modifying the legacy configuration object.
	 *
	 * @param legacy the legacy telemetry producer configuration
	 * @return the producer configuration selected from the runtime and legacy settings
	 */
	public WiTelemetryConfig resolveProducer(WiTelemetryConfig legacy) {
		var base = legacy == null ? new WiTelemetryConfig() : legacy;
		if (producer == null) {
			return base.validate();
		}
		return new WiTelemetryConfig()
				.setFlushIntervalMs(producer.flushIntervalMs() == null ? base.getFlushIntervalMs() : producer.flushIntervalMs())
				.setFlushBatchSize(producer.flushBatchSize() == null ? base.getFlushBatchSize() : producer.flushBatchSize())
				.setMaxPoolSize(producer.maxPoolSize() == null ? base.getMaxPoolSize() : producer.maxPoolSize())
				.setCollectorAddress(producer.collectorAddress() == null ? base.getCollectorAddress() : producer.collectorAddress())
				.setMaxBatchBytes(producer.maxBatchBytes() == null ? base.getMaxBatchBytes() : producer.maxBatchBytes())
				.setMaxPendingBytes(producer.maxPendingBytes() == null ? base.getMaxPendingBytes() : producer.maxPendingBytes())
				.setEnabledTypes(producer.enabledTypes() == null ? base.getEnabledTypes() : producer.enabledTypes())
				.validate();
	}

	private static void positive(Number value, String path) {
		if (value != null && value.longValue() <= 0) {
			throw new IllegalArgumentException(path + " must be positive");
		}
	}

	/** Enforces version-local fields and exact integer types independently of the application JSON mapper. */
	public static final class Reader extends JsonDeserializer<TelemetryConfig> {

		/** Creates the reader used to validate and load telemetry configuration from JSON. */
		public Reader() {
		}
		@Override
		public TelemetryConfig deserialize(JsonParser parser, DeserializationContext context) throws IOException {
			JsonNode root = parser.readValueAsTree();
			String path = "telemetryConfig";
			if (!root.isObject()) throw new IllegalArgumentException(path + " must be an object");
			Integer version = integer(root, "schemaVersion", path);
			if (version == null || version != VERSION) {
				throw new IllegalArgumentException(path + ".schemaVersion must be " + VERSION + " (found " + version + ")");
			}
			fields(root, path, Set.of("schemaVersion", "producer", "events", "liveTraffic", "trends", "nodeResources", "gatewayUniqueIp",
					"health", "resourceHistory", "performance", "infrastructureHistory"));
			return new TelemetryConfig(version, producer(root.get("producer")), events(root.get("events")),
					liveTraffic(root.get("liveTraffic")), trends(root.get("trends")), nodeResources(root.get("nodeResources")),
					gatewayUniqueIp(root.get("gatewayUniqueIp")), health(root.get("health")), resourceHistory(root.get("resourceHistory")),
					performance(root.get("performance")), infrastructureHistory(root.get("infrastructureHistory")));
		}

		private static InfrastructureHistoryConfig infrastructureHistory(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.infrastructureHistory";
			fields(node, path, Set.of("queuesEnabled", "cachesEnabled", "sampleIntervalMs", "maxResourcesPerNode", "storage",
					"cacheRatesEnabled", "queueRatesEnabled", "queueWorkerHistoryEnabled", "maxWorkersPerNode", "producerHistoryEnabled"));
			var storage = resourceHistory(node.get("storage"), path + ".storage");
			if (storage == null) storage = resourceHistory(com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode(), path + ".storage");
			return new InfrastructureHistoryConfig(enabled(node, "queuesEnabled", path), enabled(node, "cachesEnabled", path),
					integerOrDefault(node, "sampleIntervalMs", path, 5000), integerOrDefault(node, "maxResourcesPerNode", path, 32), storage,
					enabled(node, "cacheRatesEnabled", path), enabled(node, "queueRatesEnabled", path), enabled(node, "queueWorkerHistoryEnabled", path),
					node.has("maxWorkersPerNode") ? integerOrDefault(node, "maxWorkersPerNode", path, InfrastructureHistoryConfig.MAX_WORKERS_PER_NODE) : null,
					enabled(node, "producerHistoryEnabled", path));
		}
		private static PerformanceHistoryConfig performance(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.performance";
			fields(node, path, Set.of("httpEnabled", "eventBusEnabled", "maxPendingBuckets", "maxSeries", "storage", "resources"));
			var storage = trends(node.get("storage"), path + ".storage");
			if (storage == null) storage = new TrendConfig(false, null, 64L * 1024 * 1024, TrendConfig.DEFAULT_LATENESS_SECONDS,
					TrendConfig.DEFAULT_POLL_MS, TrendConfig.DEFAULT_QUERY_BUCKETS, TrendConfig.DEFAULT_TIERS);
			return new PerformanceHistoryConfig(enabled(node, "httpEnabled", path), enabled(node, "eventBusEnabled", path),
					integerOrDefault(node, "maxPendingBuckets", path, PerformanceHistoryConfig.DEFAULT_PENDING_BUCKETS),
					integerOrDefault(node, "maxSeries", path, PerformanceHistoryConfig.DEFAULT_MAX_SERIES), storage,
					performanceResources(node.get("resources"), path + ".resources"));
		}

		private static PerformanceHistoryConfig.Resources performanceResources(JsonNode node, String path) {
			if (node == null) return null;
			fields(node, path, Set.of("httpEnabled", "eventBusEnabled", "maxResourcesPerNode", "maxSeries", "maxDiskBytes"));
			Long diskBytes = longInteger(node, "maxDiskBytes", path);
			return new PerformanceHistoryConfig.Resources(enabled(node, "httpEnabled", path), enabled(node, "eventBusEnabled", path),
					integerOrDefault(node, "maxResourcesPerNode", path, PerformanceHistoryConfig.Resources.DEFAULT_MAX_RESOURCES),
					integerOrDefault(node, "maxSeries", path, PerformanceHistoryConfig.Resources.DEFAULT_MAX_SERIES),
					diskBytes == null ? PerformanceHistoryConfig.Resources.DEFAULT_DISK_BYTES : diskBytes);
		}

		private static ResourceHistoryConfig resourceHistory(JsonNode node) {
			return resourceHistory(node, "telemetryConfig.resourceHistory");
		}

		private static ResourceHistoryConfig resourceHistory(JsonNode node, String path) {
			if (node == null) return null;
			fields(node, path, Set.of("enabled", "directory", "pollIntervalMs", "maxPendingSamples", "maxDiskBytes", "maxSeries", "maxQueryBuckets",
					"tiers", "gc", "tcpListenerDetails"));
			Long bytes = longInteger(node, "maxDiskBytes", path);
			return new ResourceHistoryConfig(enabled(node, "enabled", path), text(node, "directory", path),
					integerOrDefault(node, "pollIntervalMs", path, ResourceHistoryConfig.DEFAULT_POLL_MS),
					integerOrDefault(node, "maxPendingSamples", path, ResourceHistoryConfig.DEFAULT_PENDING),
					bytes == null ? ResourceHistoryConfig.DEFAULT_DISK_BYTES : bytes,
					integerOrDefault(node, "maxSeries", path, ResourceHistoryConfig.DEFAULT_SERIES),
					integerOrDefault(node, "maxQueryBuckets", path, ResourceHistoryConfig.DEFAULT_QUERY_BUCKETS), resourceTiers(node.get("tiers"), path),
					gc(node.get("gc"), path + ".gc"), tcpListenerDetails(node.get("tcpListenerDetails"), path + ".tcpListenerDetails"));
		}

		private static ResourceHistoryConfig.TcpListenerDetails tcpListenerDetails(JsonNode node, String path) {
			if (node == null) return null;
			fields(node, path, Set.of("enabled", "maxDiskBytes", "maxSeries"));
			Long disk = longInteger(node, "maxDiskBytes", path);
			return new ResourceHistoryConfig.TcpListenerDetails(enabled(node, "enabled", path),
					disk == null ? ResourceHistoryConfig.TcpListenerDetails.DEFAULT_DISK_BYTES : disk,
					integerOrDefault(node, "maxSeries", path, ResourceHistoryConfig.TcpListenerDetails.DEFAULT_MAX_SERIES));
		}

		private static ResourceHistoryConfig.Gc gc(JsonNode node, String path) {
			var defaults = ResourceHistoryConfig.Gc.DEFAULT;
			if (node == null) return defaults;
			fields(node, path, Set.of("enabled", "maxPendingSlices", "maxRecordingBytes"));
			Long bytes = longInteger(node, "maxRecordingBytes", path);
			return new ResourceHistoryConfig.Gc(enabled(node, "enabled", path),
					integerOrDefault(node, "maxPendingSlices", path, defaults.maxPendingSlices()), bytes == null ? defaults.maxRecordingBytes() : bytes);
		}

		private static List<ResourceHistoryConfig.Tier> resourceTiers(JsonNode node, String path) {
			if (node == null) return ResourceHistoryConfig.DEFAULT_TIERS;
			String field = path + ".tiers";
			if (!node.isArray() || node.size() < 1 || node.size() > 3) throw new IllegalArgumentException(field + " must contain one to three layers");
			var tiers = new ArrayList<ResourceHistoryConfig.Tier>();
			for (var tier : node) {
				fields(tier, field, Set.of("resolutionSeconds", "retentionSeconds"));
				Integer width = integer(tier, "resolutionSeconds", field);
				Integer retention = integer(tier, "retentionSeconds", field);
				if (width == null || retention == null) throw new IllegalArgumentException(field + " requires resolutionSeconds and retentionSeconds");
				tiers.add(new ResourceHistoryConfig.Tier(width, retention));
			}
			return tiers;
		}

		private static Health health(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.health";
			fields(node, path, Set.of("pollIntervalMs", "staleAfterMs", "maxNodes"));
			int interval = integerOrDefault(node, "pollIntervalMs", path, Health.DEFAULT.pollIntervalMs());
			int stale = integerOrDefault(node, "staleAfterMs", path, Math.max(Health.DEFAULT.staleAfterMs(), 2 * Math.clamp(interval, 0, 60000)));
			return new Health(interval, stale, integerOrDefault(node, "maxNodes", path, Health.DEFAULT.maxNodes()));
		}

		private static GatewayUniqueIpConfig gatewayUniqueIp(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.gatewayUniqueIp";
			fields(node, path, Set.of("dailyEnabled", "monthlyEnabled", "timeZone", "precision", "dailyRetention",
					"monthlyRetention", "maxGatewayBytes", "maxDiskBytes", "pollIntervalMs", "keyFile", "gatewayId", "directory"));
			String zone = text(node, "timeZone", path);
			return new GatewayUniqueIpConfig(enabled(node, "dailyEnabled", path), enabled(node, "monthlyEnabled", path),
					zone == null ? "UTC" : zone, integerOrDefault(node, "precision", path, GatewayUniqueIpConfig.DEFAULT_PRECISION),
					integerOrDefault(node, "dailyRetention", path, GatewayUniqueIpConfig.DEFAULT_DAILY_RETENTION),
					integerOrDefault(node, "monthlyRetention", path, GatewayUniqueIpConfig.DEFAULT_MONTHLY_RETENTION),
					integerOrDefault(node, "maxGatewayBytes", path, GatewayUniqueIpConfig.DEFAULT_GATEWAY_BYTES),
					integerOrDefault(node, "maxDiskBytes", path, GatewayUniqueIpConfig.DEFAULT_DISK_BYTES),
					integerOrDefault(node, "pollIntervalMs", path, GatewayUniqueIpConfig.DEFAULT_POLL_MS),
					text(node, "keyFile", path), text(node, "gatewayId", path), text(node, "directory", path));
		}

		private static String text(JsonNode node, String name, String path) {
			JsonNode value = node.get(name);
			if (value == null) return null;
			if (!value.isTextual()) throw new IllegalArgumentException(path + "." + name + " must be a string");
			return value.textValue();
		}

		private static NodeResources nodeResources(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.nodeResources";
			fields(node, path, Set.of("jvmEnabled", "environmentEnabled", "sampleIntervalMs"));
			return new NodeResources(enabled(node, "jvmEnabled", path), enabled(node, "environmentEnabled", path),
					integerOrDefault(node, "sampleIntervalMs", path, NodeResources.DEFAULT_SAMPLE_INTERVAL_MS));
		}

		private static boolean enabled(JsonNode node, String name, String path) {
			JsonNode value = node.get(name);
			if (value == null) return false;
			if (!value.isBoolean()) throw new IllegalArgumentException(path + "." + name + " must be a boolean");
			return value.booleanValue();
		}

		private static Producer producer(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.producer";
			fields(node, path, Set.of("flushIntervalMs", "flushBatchSize", "maxPoolSize", "collectorAddress",
					"maxBatchBytes", "maxPendingBytes", "enabledTypes"));
			JsonNode address = node.get("collectorAddress");
			if (address != null && !address.isTextual()) {
				throw new IllegalArgumentException(path + ".collectorAddress must be a string");
			}
			return new Producer(longInteger(node, "flushIntervalMs", path), integer(node, "flushBatchSize", path),
					integer(node, "maxPoolSize", path), address == null ? null : address.textValue(),
					longInteger(node, "maxBatchBytes", path), longInteger(node, "maxPendingBytes", path),
					enabledTypes(node.get("enabledTypes"), path + ".enabledTypes"));
		}

		private static Set<WiTelemetryType> enabledTypes(JsonNode node, String path) {
			if (node == null) return null;
			if (!node.isArray()) throw new IllegalArgumentException(path + " must be an array of telemetry types");
			var types = EnumSet.noneOf(WiTelemetryType.class);
			for (JsonNode item : node) {
				if (!item.isTextual()) throw new IllegalArgumentException(path + " must contain telemetry type names");
				try {
					types.add(WiTelemetryType.valueOf(item.textValue()));
				} catch (IllegalArgumentException invalidType) {
					throw new IllegalArgumentException(path + " contains an unknown telemetry type " + item.textValue());
				}
			}
			return types;
		}

		private static Events events(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.events";
			fields(node, path, Set.of("retentionMs", "maxRecords", "maxBytes"));
			return new Events(longInteger(node, "retentionMs", path), integer(node, "maxRecords", path),
					longInteger(node, "maxBytes", path));
		}

		private static LiveTraffic liveTraffic(JsonNode node) {
			if (node == null) return null;
			String path = "telemetryConfig.liveTraffic";
			fields(node, path, Set.of("windowSeconds", "bucketSeconds", "maxAddresses", "maxEdges", "countryFile"));
			JsonNode file = node.get("countryFile");
			if (file != null && !file.isTextual()) {
				throw new IllegalArgumentException(path + ".countryFile must be a string");
			}
			return new LiveTraffic(integerOrDefault(node, "windowSeconds", path, LiveTraffic.DEFAULT_WINDOW_SECONDS),
					integerOrDefault(node, "bucketSeconds", path, LiveTraffic.DEFAULT_BUCKET_SECONDS),
					integerOrDefault(node, "maxAddresses", path, LiveTraffic.DEFAULT_MAX_ADDRESSES),
					integerOrDefault(node, "maxEdges", path, LiveTraffic.DEFAULT_MAX_EDGES),
					file == null ? null : file.textValue());
		}

		private static int integerOrDefault(JsonNode node, String name, String path, int defaultValue) {
			Integer value = integer(node, name, path);
			return value == null ? defaultValue : value;
		}

		private static TrendConfig trends(JsonNode node) {
			return trends(node, "telemetryConfig.trends");
		}

		private static TrendConfig trends(JsonNode node, String path) {
			if (node == null) return null;
			fields(node, path, Set.of("enabled", "directory", "maxDiskBytes", "allowedLatenessSeconds", "pollIntervalMs",
					"maxQueryBuckets", "tiers"));
			boolean enabled = enabled(node, "enabled", path);
			JsonNode directory = node.get("directory");
			if (directory != null && !directory.isNull() && !directory.isTextual()) {
				throw new IllegalArgumentException(path + ".directory must be a string");
			}
			Long diskBytes = longInteger(node, "maxDiskBytes", path);
			return new TrendConfig(enabled, directory == null ? null : directory.textValue(),
					diskBytes == null ? TrendConfig.DEFAULT_DISK_BYTES : diskBytes,
					integerOrDefault(node, "allowedLatenessSeconds", path, TrendConfig.DEFAULT_LATENESS_SECONDS),
					integerOrDefault(node, "pollIntervalMs", path, TrendConfig.DEFAULT_POLL_MS),
					integerOrDefault(node, "maxQueryBuckets", path, TrendConfig.DEFAULT_QUERY_BUCKETS), tiers(node.get("tiers"), path));
		}

		private static List<TrendConfig.Tier> tiers(JsonNode node, String path) {
			if (node == null) return TrendConfig.DEFAULT_TIERS;
			String field = path + ".tiers";
			if (!node.isArray()) throw new IllegalArgumentException(field + " must be an array");
			var tiers = new ArrayList<TrendConfig.Tier>();
			for (JsonNode row : node) {
				fields(row, field, Set.of("resolutionSeconds", "retentionSeconds", "maxBytes"));
				Integer width = integer(row, "resolutionSeconds", field);
				Long retention = longInteger(row, "retentionSeconds", field);
				Long bytes = longInteger(row, "maxBytes", field);
				if (width == null || retention == null || bytes == null) {
					throw new IllegalArgumentException(field + " requires resolutionSeconds, retentionSeconds and maxBytes");
				}
				tiers.add(new TrendConfig.Tier(width, retention, bytes));
			}
			return tiers;
		}

		private static void fields(JsonNode node, String path, Set<String> allowed) {
			if (!node.isObject()) throw new IllegalArgumentException(path + " must be an object");
			node.fieldNames().forEachRemaining(name -> {
				if (!allowed.contains(name)) {
					throw new IllegalArgumentException(path + "." + name + " is unsupported in telemetryConfig schemaVersion " + VERSION);
				}
			});
		}

		private static Integer integer(JsonNode node, String name, String path) {
			Long value = longInteger(node, name, path);
			if (value == null) return null;
			if (value < Integer.MIN_VALUE || value > Integer.MAX_VALUE) {
				throw new IllegalArgumentException(path + "." + name + " must fit in a 32-bit integer");
			}
			return value.intValue();
		}

		private static Long longInteger(JsonNode node, String name, String path) {
			JsonNode value = node.get(name);
			if (value == null) return null;
			if (!value.isIntegralNumber() || !value.canConvertToLong()) {
				throw new IllegalArgumentException(path + "." + name + " must be a 64-bit integer");
			}
			return value.longValue();
		}
	}
}
