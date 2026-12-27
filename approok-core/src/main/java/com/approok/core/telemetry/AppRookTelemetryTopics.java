package com.approok.core.telemetry;

/** EventBus topics shared with {@link WiTelemetryTopics} throughout 1.x. */
public final class AppRookTelemetryTopics {

	/** Address for ingesting telemetry batches. */
	public static final String TELEMETRY_INGEST = WiTelemetryTopics.TELEMETRY_INGEST;

	/** Reserved query address. */
	public static final String TELEMETRY_QUERY = WiTelemetryTopics.TELEMETRY_QUERY;

	private AppRookTelemetryTopics() {
	}
}
