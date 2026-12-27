package com.approok.core.telemetry;

import com.approok.core.Context;

/** Starts and looks up a telemetry pool in the context shared with {@link WiTelemetry}. */
public final class AppRookTelemetry {

	private AppRookTelemetry() {
	}

	/**
	 * Starts a new pool. The owner must stop any previously scheduled pool.
	 * @param context owning context
	 * @param config producer settings, or null for defaults
	 * @return the started pool
	 */
	public static AppRookTelemetryPool init(Context context, WiTelemetryConfig config) {
		return WiTelemetry.start(context, new AppRookTelemetryPool(context, config == null ? null : config.validate()));
	}

	/**
	 * Returns the original registered object, including pools created by legacy applications.
	 * @param context context to inspect
	 * @return the shared pool, or null if none is available
	 */
	public static WiTelemetryPool get(Context context) {
		return WiTelemetry.get(context);
	}
}
