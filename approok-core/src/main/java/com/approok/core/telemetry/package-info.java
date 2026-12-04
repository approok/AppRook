/**
 * Buffers node-local telemetry and publishes batches to a collector address on the
 * EventBus. Initialize once per context, publish samples after startup, then stop the
 * pool to cancel its scheduled flush. Treat delivery as best effort.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.core.telemetry.WiTelemetry;
 * import com.approok.core.telemetry.WiTelemetryConfig;
 * import com.approok.core.telemetry.WiTelemetryPool;
 *
 * static WiTelemetryPool startTelemetry(Context context) {
 *     return WiTelemetry.init(context, new WiTelemetryConfig());
 * }
 * }
 */
package com.approok.core.telemetry;
