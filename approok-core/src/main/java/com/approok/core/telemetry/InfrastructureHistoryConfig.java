package com.approok.core.telemetry;

import java.io.Serializable;
import java.util.Objects;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Startup policy for infrastructure and telemetry-producer history.
 *
 * @param queuesEnabled whether queue readings are collected
 * @param cachesEnabled whether cache readings are collected
 * @param sampleIntervalMs the sampling interval in milliseconds
 * @param maxResourcesPerNode the maximum number of resources tracked per node
 * @param storage the history storage settings
 * @param cacheRatesEnabled whether cache operation rates are collected
 * @param queueRatesEnabled whether queue operation rates are collected
 * @param queueWorkerHistoryEnabled whether queue worker activity is collected
 * @param maxWorkersPerNode the worker limit per node
 * @param producerHistoryEnabled whether telemetry producer history is collected
 */
public record InfrastructureHistoryConfig(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs,
		int maxResourcesPerNode, ResourceHistoryConfig storage,
		@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean cacheRatesEnabled,
		@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean queueRatesEnabled,
		@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean queueWorkerHistoryEnabled,
		@JsonInclude(JsonInclude.Include.NON_NULL) Integer maxWorkersPerNode,
		@JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean producerHistoryEnabled) implements Serializable {
	public static final int MAX_REPORT_SAMPLES = 8;
	public static final int MAX_WORKERS_PER_NODE = 8;

	/**
	 * Configures queue and cache readings with rate, worker, and producer collection disabled.
	 *
	 * @param queuesEnabled whether queue readings are collected
	 * @param cachesEnabled whether cache readings are collected
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param maxResourcesPerNode the maximum number of resources tracked per node
	 * @param storage the history storage settings
	 */
	public InfrastructureHistoryConfig(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs,
			int maxResourcesPerNode, ResourceHistoryConfig storage) {
		this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, storage, false, false, false, null);
	}

	/**
	 * Configures queue and cache readings with optional cache rates.
	 *
	 * @param queuesEnabled whether queue readings are collected
	 * @param cachesEnabled whether cache readings are collected
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param maxResourcesPerNode the maximum number of resources tracked per node
	 * @param storage the history storage settings
	 * @param cacheRatesEnabled whether cache operation rates are collected
	 */
	public InfrastructureHistoryConfig(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs,
			int maxResourcesPerNode, ResourceHistoryConfig storage, boolean cacheRatesEnabled) {
		this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, storage, cacheRatesEnabled, false, false, null);
	}

	/**
	 * Configures queue and cache readings with optional rates for both.
	 *
	 * @param queuesEnabled whether queue readings are collected
	 * @param cachesEnabled whether cache readings are collected
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param maxResourcesPerNode the maximum number of resources tracked per node
	 * @param storage the history storage settings
	 * @param cacheRatesEnabled whether cache operation rates are collected
	 * @param queueRatesEnabled whether queue operation rates are collected
	 */
	public InfrastructureHistoryConfig(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs,
			int maxResourcesPerNode, ResourceHistoryConfig storage, boolean cacheRatesEnabled, boolean queueRatesEnabled) {
		this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, storage, cacheRatesEnabled, queueRatesEnabled, false, null);
	}

	/**
	 * Configures queue, cache, rate, and worker collection without producer history.
	 *
	 * @param queuesEnabled whether queue readings are collected
	 * @param cachesEnabled whether cache readings are collected
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param maxResourcesPerNode the maximum number of resources tracked per node
	 * @param storage the history storage settings
	 * @param cacheRatesEnabled whether cache operation rates are collected
	 * @param queueRatesEnabled whether queue operation rates are collected
	 * @param queueWorkerHistoryEnabled whether queue worker activity is collected
	 * @param maxWorkersPerNode the worker limit per node
	 */
	public InfrastructureHistoryConfig(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs,
			int maxResourcesPerNode, ResourceHistoryConfig storage, boolean cacheRatesEnabled, boolean queueRatesEnabled,
			boolean queueWorkerHistoryEnabled, Integer maxWorkersPerNode) {
		this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, storage, cacheRatesEnabled, queueRatesEnabled,
				queueWorkerHistoryEnabled, maxWorkersPerNode, false);
	}

	/**
	 * Validates the sampling and storage policy. Polling must keep up with the buffer when any
	 * history source is enabled.
	 *
	 * @param queuesEnabled whether queue readings are collected
	 * @param cachesEnabled whether cache readings are collected
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param maxResourcesPerNode the maximum number of resources tracked per node
	 * @param storage the history storage settings
	 * @param cacheRatesEnabled whether cache operation rates are collected
	 * @param queueRatesEnabled whether queue operation rates are collected
	 * @param queueWorkerHistoryEnabled whether queue worker activity is collected
	 * @param maxWorkersPerNode the worker limit per node
	 * @param producerHistoryEnabled whether telemetry producer history is collected
	 * @throws IllegalArgumentException if limits are invalid or the storage policy cannot support
	 *     this collection
	 */
	public InfrastructureHistoryConfig {
		Objects.requireNonNull(storage, "telemetryConfig.infrastructureHistory.storage is required");
		if (sampleIntervalMs < 1000 || sampleIntervalMs > 60_000) invalid("sampleIntervalMs must be between 1000 and 60000");
		if (maxResourcesPerNode < 1 || maxResourcesPerNode > 64) invalid("maxResourcesPerNode must be between 1 and 64");
		if (maxWorkersPerNode != null && (maxWorkersPerNode < 1 || maxWorkersPerNode > MAX_WORKERS_PER_NODE))
			invalid("maxWorkersPerNode must be between 1 and " + MAX_WORKERS_PER_NODE);
		boolean enabled = queuesEnabled || cachesEnabled || cacheRatesEnabled || queueRatesEnabled || queueWorkerHistoryEnabled || producerHistoryEnabled;
		if (enabled && !storage.enabled()) invalid("storage.enabled is required when collection is enabled");
		if (storage.gc().enabled()) invalid("storage does not collect GC");
		if (enabled && storage.pollIntervalMs() >= Math.min(MAX_REPORT_SAMPLES, storage.maxPendingSamples()) * sampleIntervalMs)
			invalid("storage.pollIntervalMs must be shorter than the sample buffer and report window");
	}

	/**
	 * {@return whether at least one infrastructure or producer history source is enabled}
	 */
	public boolean enabled() {
		return queuesEnabled || cachesEnabled || cacheRatesEnabled || queueRatesEnabled || queueWorkerHistoryEnabled || producerHistoryEnabled;
	}
	/**
	 * {@return the configured worker limit or {@link #MAX_WORKERS_PER_NODE} when absent}
	 */
	public int workerLimit() { return maxWorkersPerNode == null ? MAX_WORKERS_PER_NODE : maxWorkersPerNode; }

	private static void invalid(String detail) { throw new IllegalArgumentException("telemetryConfig.infrastructureHistory." + detail); }
}
