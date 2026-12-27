package com.approok.core.telemetry;

import com.approok.core.Context;

/**
 * AppRook name for the bounded producer queue in {@link WiTelemetryPool}.
 * Use {@link AppRookTelemetry#init} to start and register the pool automatically.
 */
public class AppRookTelemetryPool extends WiTelemetryPool {

	/**
	 * Creates an unscheduled pool.
	 * @param context owner of the queue and periodic flush
	 * @param config producer settings, or null for defaults
	 */
	public AppRookTelemetryPool(Context context, WiTelemetryConfig config) {
		super(context, config);
	}
}
