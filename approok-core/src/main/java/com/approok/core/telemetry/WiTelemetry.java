package com.approok.core.telemetry;

import com.approok.core.Context;

/**
 * Starts a telemetry pool for a running context and makes it available through a context
 * attribute. Keep the returned reference to flush or stop the pool.
 */
public final class WiTelemetry {

	private static final String CTX_KEY = "wiTelemetry.pool";

	private WiTelemetry() {
	}

	/**
	 * Creates and starts a new pool with the supplied settings. An earlier pool remains
	 * active until its owner stops it.
	 * @param context owning context
	 * @param cfg telemetry settings, or null to use defaults
	 * @return the started pool
	 */
	public static WiTelemetryPool init(Context context, WiTelemetryConfig cfg) {
		return start(context, new WiTelemetryPool(context, cfg == null ? null : cfg.validate()));
	}

	static <P extends WiTelemetryPool> P start(Context context, P pool) {
		pool.start();
		try {
			if (context.getAttributes() != null) {
				context.getAttributes().put(CTX_KEY, pool);
			}
		} catch (Exception ignore) {
		}
		return pool;
	}

	/**
	 * Finds the pool registered in the context attributes.
	 * @param context context to inspect
	 * @return the registered pool, or null when unavailable
	 */
	public static WiTelemetryPool get(Context context) {
		try {
			Object v = context.getAttributes() != null ? context.getAttributes().get(CTX_KEY) : null;
			if (v instanceof WiTelemetryPool p) {
				return p;
			}
		} catch (Exception ignore) {
		}
		return null;
	}
}
