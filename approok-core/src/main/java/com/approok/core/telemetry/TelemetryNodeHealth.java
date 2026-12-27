package com.approok.core.telemetry;

import java.util.Arrays;
import java.util.List;

import com.approok.core.Context;
import com.approok.core.traffic.TrafficDiagnostics.CountryData;

/**
 * Reports a node's effective telemetry limits and producer state. Management uses
 * {@link #topic(String)} to request this snapshot from the node.
 *
 *
 * @param nodeId the node identifier
 * @param sampledAt the sample time in epoch milliseconds
 * @param configuration the configuration reported by the node
 * @param producer the producer's current queue and delivery status, when available
 */
public record TelemetryNodeHealth(String nodeId, long sampledAt, Configuration configuration, WiTelemetryPool.State producer) {
	public static final int MAX_BYTES = 16 * 1024;

	/**
	 * Builds the cluster topic used to read a node's telemetry health.
	 *
	 * @param nodeId the node identifier
	 * @return the node's telemetry health topic
	 */
	public static String topic(String nodeId) { return nodeId + "-telemetry-health"; }

	/**
	 * Takes a snapshot of the permitted telemetry settings and producer state.
	 *
	 * @param context the AppRook runtime context
	 * @return the node's telemetry health snapshot
	 */
	public static TelemetryNodeHealth sample(Context context) {
		var pool = AppRookTelemetry.get(context);
		var config = context.getAppRookConfig().getTelemetryConfig();
		var diagnostics = context.trafficDiagnostics();
		var live = diagnostics.config();
		var history = diagnostics.gatewaySourceHistory();
		var resources = config == null ? null : config.nodeResources();
		var resourceHistory = config == null ? null : config.resourceHistory();
		var ip = history == null || config == null ? null : config.gatewayUniqueIp();
		var trend = diagnostics.trends() == null || config == null ? null : config.trends();
		var performance = context.performanceHistory();
		var infrastructure = config == null ? null : config.infrastructureHistory();
		var settings = new Configuration(pool == null ? null : producerPolicy(pool),
				new Live(live.windowSeconds(), live.bucketSeconds(), live.maxAddresses(), live.maxEdges(), diagnostics.gatewayCountryData()),
				trend == null ? null : new Trends(trend.tiers().getFirst().resolutionSeconds(), trend.allowedLatenessSeconds()),
				ip == null ? null : new GatewayIp(ip.dailyEnabled(), ip.monthlyEnabled(), ip.timeZone(), ip.precision(),
						ip.dailyRetention(), ip.monthlyRetention(), ip.maxGatewayBytes()),
				new Resources(resources != null && resources.jvmEnabled(), resources != null && resources.environmentEnabled(),
						resources != null && (resources.jvmEnabled() || resources.environmentEnabled()) ? resources.sampleIntervalMs() : null,
						resourceHistory != null && resourceHistory.enabled() && resources != null && (resources.jvmEnabled() || resources.environmentEnabled()),
						resourceHistory != null && resourceHistory.gc().enabled() ? resourceHistory.gc() : null),
				performance == null ? null : new Performance(performance.settings().httpEnabled(), performance.settings().eventBusEnabled(),
						config.performance().maxPendingBuckets(), config.performance().storage().tiers().getFirst().resolutionSeconds()),
				infrastructure == null || !infrastructure.enabled() ? null : new Infrastructure(infrastructure.queuesEnabled(),
						infrastructure.cachesEnabled(), infrastructure.sampleIntervalMs(), infrastructure.maxResourcesPerNode(),
						infrastructure.storage().maxPendingSamples(), infrastructure.cacheRatesEnabled(), infrastructure.queueRatesEnabled(),
						infrastructure.queueWorkerHistoryEnabled(), infrastructure.workerLimit(), infrastructure.producerHistoryEnabled()));
		return new TelemetryNodeHealth(context.id(), System.currentTimeMillis(), settings, pool == null ? null : pool.health());
	}

	private static Producer producerPolicy(WiTelemetryPool pool) {
		var config = pool.getConfig();
		return new Producer(Math.max(100, config.getFlushIntervalMs()), config.getFlushBatchSize(), config.getMaxPoolSize(),
				limit(pool.maxBatchBytes()), limit(pool.maxPendingBytes()), Arrays.stream(AppRookTelemetryType.values()).filter(config::allows).toList());
	}

	private static Long limit(long value) { return value == Long.MAX_VALUE ? null : value; }

	/**
	 * The telemetry features and limits this node reports to Management.
	 *
	 * @param producer the effective producer configuration, when available
	 * @param live the settings for the live traffic collector
	 * @param trends the historical traffic settings
	 * @param gatewayIp the gateway source-address summary settings
	 * @param resources the settings for JVM and host readings and history
	 * @param performance the performance history settings
	 * @param infrastructureHistory the infrastructure history settings
	 */
	public record Configuration(Producer producer, Live live, Trends trends, GatewayIp gatewayIp, Resources resources, Performance performance,
			Infrastructure infrastructureHistory) {
		/**
		 * Reports telemetry configuration without infrastructure history settings.
		 *
		 * @param producer the effective producer configuration, when available
		 * @param live the settings for the live traffic collector
		 * @param trends the historical traffic settings
		 * @param gatewayIp the gateway source-address summary settings
		 * @param resources the settings for JVM and host readings and history
		 * @param performance the performance history settings
		 */
		public Configuration(Producer producer, Live live, Trends trends, GatewayIp gatewayIp, Resources resources, Performance performance) {
			this(producer, live, trends, gatewayIp, resources, performance, null);
		}
		/**
		 * Reports telemetry configuration without performance or infrastructure history settings.
		 *
		 * @param producer the effective producer configuration, when available
		 * @param live the settings for the live traffic collector
		 * @param trends the historical traffic settings
		 * @param gatewayIp the gateway source-address summary settings
		 * @param resources the settings for JVM and host readings and history
		 */
		public Configuration(Producer producer, Live live, Trends trends, GatewayIp gatewayIp, Resources resources) {
			this(producer, live, trends, gatewayIp, resources, null);
		}
	}
	/**
	 * Reports the enabled protocols and resolution of performance history.
	 *
	 * @param httpEnabled whether HTTP measurements are enabled
	 * @param eventBusEnabled whether event bus measurements are enabled
	 * @param maxPendingBuckets the maximum number of buckets awaiting collection
	 * @param resolutionSeconds the bucket width in seconds
	 */
	public record Performance(boolean httpEnabled, boolean eventBusEnabled, int maxPendingBuckets, int resolutionSeconds) {}
	/**
	 * Reports the enabled infrastructure sources and the node's collection limits.
	 *
	 * @param queuesEnabled whether queue readings are collected
	 * @param cachesEnabled whether cache readings are collected
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param maxResourcesPerNode the maximum number of resources tracked per node
	 * @param maxPendingSamples the maximum number of samples waiting to be collected
	 * @param cacheRatesEnabled whether cache operation rates are collected
	 * @param queueRatesEnabled whether queue operation rates are collected
	 * @param queueWorkerHistoryEnabled whether queue worker activity is collected
	 * @param maxWorkersPerNode the worker limit per node
	 * @param producerHistoryEnabled whether telemetry producer history is collected
	 */
	public record Infrastructure(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, int maxResourcesPerNode,
			int maxPendingSamples, boolean cacheRatesEnabled, boolean queueRatesEnabled, boolean queueWorkerHistoryEnabled, int maxWorkersPerNode,
			boolean producerHistoryEnabled) {
		/**
		 * Reports configuration for queue and cache gauges.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param maxResourcesPerNode the maximum number of resources tracked per node
		 * @param maxPendingSamples the maximum number of samples waiting to be collected
		 */
		public Infrastructure(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, int maxResourcesPerNode, int maxPendingSamples) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, maxPendingSamples, false);
		}
		/**
		 * Reports queue and cache history settings, including optional cache rates.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param maxResourcesPerNode the maximum number of resources tracked per node
		 * @param maxPendingSamples the maximum number of samples waiting to be collected
		 * @param cacheRatesEnabled whether cache operation rates are collected
		 */
		public Infrastructure(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, int maxResourcesPerNode, int maxPendingSamples,
				boolean cacheRatesEnabled) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, maxPendingSamples, cacheRatesEnabled, false);
		}
		/**
		 * Reports queue and cache history settings and optional rates for both.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param maxResourcesPerNode the maximum number of resources tracked per node
		 * @param maxPendingSamples the maximum number of samples waiting to be collected
		 * @param cacheRatesEnabled whether cache operation rates are collected
		 * @param queueRatesEnabled whether queue operation rates are collected
		 */
		public Infrastructure(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, int maxResourcesPerNode, int maxPendingSamples,
				boolean cacheRatesEnabled, boolean queueRatesEnabled) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, maxPendingSamples, cacheRatesEnabled, queueRatesEnabled,
					false, InfrastructureHistoryConfig.MAX_WORKERS_PER_NODE);
		}
		/**
		 * Reports infrastructure settings without telemetry producer history.
		 *
		 * @param queuesEnabled whether queue readings are collected
		 * @param cachesEnabled whether cache readings are collected
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param maxResourcesPerNode the maximum number of resources tracked per node
		 * @param maxPendingSamples the maximum number of samples waiting to be collected
		 * @param cacheRatesEnabled whether cache operation rates are collected
		 * @param queueRatesEnabled whether queue operation rates are collected
		 * @param queueWorkerHistoryEnabled whether queue worker activity is collected
		 * @param maxWorkersPerNode the worker limit per node
		 */
		public Infrastructure(boolean queuesEnabled, boolean cachesEnabled, int sampleIntervalMs, int maxResourcesPerNode, int maxPendingSamples,
				boolean cacheRatesEnabled, boolean queueRatesEnabled, boolean queueWorkerHistoryEnabled, int maxWorkersPerNode) {
			this(queuesEnabled, cachesEnabled, sampleIntervalMs, maxResourcesPerNode, maxPendingSamples, cacheRatesEnabled, queueRatesEnabled,
					queueWorkerHistoryEnabled, maxWorkersPerNode, false);
		}
	}
	/**
	 * Reports the limits and cadence of the node's telemetry producer.
	 *
	 * @param flushIntervalMs the interval between flushes in milliseconds
	 * @param flushBatchSize the number of records to group in a flush
	 * @param maxPendingRecords the maximum number of records that may wait for delivery
	 * @param maxBatchBytes the maximum encoded size of one batch in bytes
	 * @param maxPendingBytes the byte limit for queued records
	 * @param enabledTypes the types of telemetry that the producer may publish
	 */
	public record Producer(long flushIntervalMs, int flushBatchSize, int maxPendingRecords, Long maxBatchBytes,
			Long maxPendingBytes, List<WiTelemetryType> enabledTypes) {}
	/**
	 * Reports the rolling window, capacity, and country lookup state for live traffic.
	 *
	 * @param windowSeconds the duration of the rolling window in seconds
	 * @param bucketSeconds the width of each bucket in seconds
	 * @param maxAddresses the maximum number of addresses retained
	 * @param maxEdges the maximum number of tracked links
	 * @param gatewayCountryData the state of the gateway's country lookup data
	 */
	public record Live(int windowSeconds, int bucketSeconds, int maxAddresses, int maxEdges, CountryData gatewayCountryData) {}
	/**
	 * Reports the finest historical traffic resolution and accepted lateness.
	 *
	 * @param resolutionSeconds the bucket width in seconds
	 * @param allowedLatenessSeconds the maximum accepted delay in seconds
	 */
	public record Trends(int resolutionSeconds, int allowedLatenessSeconds) {}
	/**
	 * Reports the periods and capacity of the gateway source-address estimates.
	 *
	 * @param dailyEnabled whether daily estimates are enabled
	 * @param monthlyEnabled whether monthly estimates are enabled
	 * @param timeZone the time zone used to close calendar-based buckets
	 * @param precision the precision used for distinct-count estimates
	 * @param dailyRetention the number of daily estimates to keep
	 * @param monthlyRetention the number of monthly estimates to keep
	 * @param maxGatewayBytes the byte budget for estimates on a gateway
	 */
	public record GatewayIp(boolean dailyEnabled, boolean monthlyEnabled, String timeZone, int precision,
			int dailyRetention, int monthlyRetention, int maxGatewayBytes) {}
	/**
	 * Reports which JVM and host readings and histories the node collects.
	 *
	 * @param jvmEnabled whether JVM resource readings are enabled
	 * @param environmentEnabled whether host resource readings are enabled
	 * @param sampleIntervalMs the sampling interval in milliseconds
	 * @param historyEnabled whether history for these readings is enabled
	 * @param gc the garbage-collection history settings or snapshot
	 */
	public record Resources(boolean jvmEnabled, boolean environmentEnabled, Integer sampleIntervalMs, boolean historyEnabled,
			ResourceHistoryConfig.Gc gc) {
		/**
		 * Reports resource sampling and history without JVM pause details.
		 *
		 * @param jvmEnabled whether JVM resource readings are enabled
		 * @param environmentEnabled whether host resource readings are enabled
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 * @param historyEnabled whether history for these readings is enabled
		 */
		public Resources(boolean jvmEnabled, boolean environmentEnabled, Integer sampleIntervalMs, boolean historyEnabled) {
			this(jvmEnabled, environmentEnabled, sampleIntervalMs, historyEnabled, null);
		}
		/**
		 * Reports resource sampling with history disabled.
		 *
		 * @param jvmEnabled whether JVM resource readings are enabled
		 * @param environmentEnabled whether host resource readings are enabled
		 * @param sampleIntervalMs the sampling interval in milliseconds
		 */
		public Resources(boolean jvmEnabled, boolean environmentEnabled, Integer sampleIntervalMs) { this(jvmEnabled, environmentEnabled, sampleIntervalMs, false); }
	}
}
