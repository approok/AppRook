package com.approok.core.telemetry;

import java.io.Serializable;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Protocol performance measurements and optional listener/topic history.
 *
 * @param httpEnabled whether HTTP measurements are enabled
 * @param eventBusEnabled whether event bus measurements are enabled
 * @param maxPendingBuckets the maximum number of buckets awaiting collection
 * @param maxSeries the maximum number of tracked time series
 * @param storage the history storage settings
 * @param resources the per-resource collection settings, or {@code null} to omit them
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record PerformanceHistoryConfig(boolean httpEnabled, boolean eventBusEnabled, int maxPendingBuckets,
		int maxSeries, TrendConfig storage, Resources resources) implements Serializable {
	public static final int DEFAULT_PENDING_BUCKETS = 32;
	public static final int DEFAULT_MAX_SERIES = 128;

	/**
	 * Configures protocol-level performance history without individual resource series.
	 *
	 * @param httpEnabled whether HTTP measurements are enabled
	 * @param eventBusEnabled whether event bus measurements are enabled
	 * @param maxPendingBuckets the maximum number of buckets awaiting collection
	 * @param maxSeries the maximum number of tracked time series
	 * @param storage the history storage settings
	 */
	public PerformanceHistoryConfig(boolean httpEnabled, boolean eventBusEnabled, int maxPendingBuckets,
			int maxSeries, TrendConfig storage) {
		this(httpEnabled, eventBusEnabled, maxPendingBuckets, maxSeries, storage, null);
	}

	/**
	 * Validates protocol history settings and optional resource collection. A protocol must be
	 * enabled before collecting resource-level data for it.
	 *
	 * @param httpEnabled whether HTTP measurements are enabled
	 * @param eventBusEnabled whether event bus measurements are enabled
	 * @param maxPendingBuckets the maximum number of buckets awaiting collection
	 * @param maxSeries the maximum number of tracked time series
	 * @param storage the history storage settings
	 * @param resources the per-resource collection settings, or {@code null} to omit them
	 * @throws IllegalArgumentException if a limit is invalid or storage cannot keep up with
	 *     collection
	 */
	public PerformanceHistoryConfig {
		Objects.requireNonNull(storage, "telemetryConfig.performance.storage is required");
		if (maxPendingBuckets < 2 || maxPendingBuckets > 128)
			throw new IllegalArgumentException("telemetryConfig.performance.maxPendingBuckets must be between 2 and 128");
		if (maxSeries < 1 || maxSeries > 4096)
			throw new IllegalArgumentException("telemetryConfig.performance.maxSeries must be between 1 and 4096");
		if ((httpEnabled || eventBusEnabled) && !storage.enabled())
			throw new IllegalArgumentException("telemetryConfig.performance.storage.enabled is required when collection is enabled");
		if ((httpEnabled || eventBusEnabled) && storage.pollIntervalMs() >= (maxPendingBuckets - 1) * storage.tiers().getFirst().widthMs())
			throw new IllegalArgumentException("telemetryConfig.performance.maxPendingBuckets must retain more than one poll interval");
		if (resources != null && (resources.httpEnabled() && !httpEnabled || resources.eventBusEnabled() && !eventBusEnabled))
			throw new IllegalArgumentException("telemetryConfig.performance.resources requires the corresponding protocol to be enabled");
	}

	/**
	 * {@return whether HTTP or event bus performance collection is enabled}
	 */
	public boolean enabled() { return httpEnabled || eventBusEnabled; }

	/**
	 * Independent admission and storage budgets for resource series.
	 *
	 * @param httpEnabled whether HTTP measurements are enabled
	 * @param eventBusEnabled whether event bus measurements are enabled
	 * @param maxResourcesPerNode the maximum number of resources tracked per node
	 * @param maxSeries the maximum number of tracked time series
	 * @param maxDiskBytes the storage budget in bytes
	 */
	public record Resources(boolean httpEnabled, boolean eventBusEnabled, int maxResourcesPerNode,
			int maxSeries, long maxDiskBytes) implements Serializable {
		public static final int DEFAULT_MAX_RESOURCES = 32;
		public static final int MAX_RESOURCES = 64;
		public static final int DEFAULT_MAX_SERIES = 256;
		public static final long DEFAULT_DISK_BYTES = 64L * 1024 * 1024;

		/**
		 * Sets the admission and storage limits for individual resource series.
		 *
		 * @param httpEnabled whether HTTP measurements are enabled
		 * @param eventBusEnabled whether event bus measurements are enabled
		 * @param maxResourcesPerNode the maximum number of resources tracked per node
		 * @param maxSeries the maximum number of tracked time series
		 * @param maxDiskBytes the storage budget in bytes
		 * @throws IllegalArgumentException if a limit is out of range
		 */
		public Resources {
			if (maxResourcesPerNode < 1 || maxResourcesPerNode > MAX_RESOURCES)
				throw new IllegalArgumentException("telemetryConfig.performance.resources.maxResourcesPerNode must be between 1 and 64");
			if (maxSeries < 1 || maxSeries > 4096)
				throw new IllegalArgumentException("telemetryConfig.performance.resources.maxSeries must be between 1 and 4096");
			if (maxDiskBytes < 16_384 || maxDiskBytes > 1024L * 1024 * 1024)
				throw new IllegalArgumentException("telemetryConfig.performance.resources.maxDiskBytes must be between 16384 and 1073741824");
		}

		/**
		 * {@return whether HTTP listener or event bus topic history is enabled}
		 */
		public boolean enabled() { return httpEnabled || eventBusEnabled; }
	}
}
