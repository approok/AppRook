package com.approok.core.telemetry;

/**
 * High-level telemetry domains.
 */
public enum WiTelemetryType implements AppRookTelemetryType {
	/** Cluster. */
	CLUSTER,
	/** Event bus. */
	EVENTBUS,
	/** TCP. */
	TCP,
	/** HTTP. */
	HTTP,
	/** Cache. */
	CACHE,
	/** Queue worker. */
	QUEUE_WORKER,
	/** Auth. */
	AUTH;

	@Override
	public WiTelemetryType asEnum() {
		return this;
	}
}
