package com.approok.core.telemetry;

import com.approok.core.Context;

/** Publishes cluster snapshots using the same producer as {@link WiClusterTelemetryProducer}. */
public final class AppRookClusterTelemetryProducer {

	/** Sample identifier consumed by Management. */
	public static final String TELEMETRY_ID = WiClusterTelemetryProducer.TELEMETRY_ID;

	private AppRookClusterTelemetryProducer() {
	}

	/**
	 * Schedules cluster snapshots on the supplied context.
	 * @param context source of cluster membership
	 * @param pool destination pool
	 * @param initialDelayMs delay before the first snapshot in milliseconds
	 * @param intervalMs requested period in milliseconds
	 * @return timer ID for cancellation
	 */
	public static long start(Context context, WiTelemetryPool pool, long initialDelayMs, long intervalMs) {
		return WiClusterTelemetryProducer.start(context, pool, initialDelayMs, intervalMs);
	}

	/**
	 * Offers one snapshot when cluster membership is available.
	 * @param context source of cluster membership
	 * @param pool destination pool
	 */
	public static void publishOnce(Context context, WiTelemetryPool pool) {
		WiClusterTelemetryProducer.publishOnce(context, pool);
	}
}
