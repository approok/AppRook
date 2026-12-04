package com.approok.core.telemetry;

/**
 * Standard EventBus addresses/topics for telemetry.
 */
public final class WiTelemetryTopics {

	private WiTelemetryTopics() {
	}

	/**
	 * Ingest endpoint on the collector side.
	 */
	public static final String TELEMETRY_INGEST = "wi-telemetry-ingest";

	/**
	 * Optional: query endpoint (future).
	 */
	public static final String TELEMETRY_QUERY = "wi-telemetry-query";
}
