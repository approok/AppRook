package com.approok.core.telemetry;

import java.util.Set;

/**
 * Producer settings for {@link AppRookTelemetry}. Shares the defaults, validation and
 * enabled domains of {@link WiTelemetryConfig}.
 */
public class AppRookTelemetryConfig extends WiTelemetryConfig {

	private static final long serialVersionUID = 1L;

	/** Creates a configuration with the default producer settings. */
	public AppRookTelemetryConfig() {
	}

	@Override
	public AppRookTelemetryConfig setMaxPoolSize(int maxPoolSize) {
		super.setMaxPoolSize(maxPoolSize);
		return this;
	}

	@Override
	public AppRookTelemetryConfig setFlushBatchSize(int flushBatchSize) {
		super.setFlushBatchSize(flushBatchSize);
		return this;
	}

	@Override
	public AppRookTelemetryConfig setFlushIntervalMs(long flushIntervalMs) {
		super.setFlushIntervalMs(flushIntervalMs);
		return this;
	}

	@Override
	public AppRookTelemetryConfig setCollectorAddress(String collectorAddress) {
		super.setCollectorAddress(collectorAddress);
		return this;
	}

	@Override
	public AppRookTelemetryConfig setMaxBatchBytes(long maxBatchBytes) {
		super.setMaxBatchBytes(maxBatchBytes);
		return this;
	}

	@Override
	public AppRookTelemetryConfig setMaxPendingBytes(long maxPendingBytes) {
		super.setMaxPendingBytes(maxPendingBytes);
		return this;
	}

	@Override
	public AppRookTelemetryConfig setEnabledTypes(Set<WiTelemetryType> enabledTypes) {
		super.setEnabledTypes(enabledTypes);
		return this;
	}

	@Override
	public AppRookTelemetryConfig validate() {
		super.validate();
		return this;
	}
}
