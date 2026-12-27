/**
 * Buffers node-local telemetry and publishes batches to a collector address on the
 * EventBus. Initialize once per context, publish samples after startup, then stop the
 * pool to cancel its scheduled flush. Treat delivery as best effort.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.core.telemetry.AppRookTelemetry;
 * import com.approok.core.telemetry.AppRookTelemetryConfig;
 * import com.approok.core.telemetry.AppRookTelemetryPool;
 *
 * static AppRookTelemetryPool startTelemetry(Context context) {
 *     return AppRookTelemetry.init(context, new AppRookTelemetryConfig());
 * }
 * }
 *
 * <h2>Telemetry names in 1.x</h2>
 * <ul>
 * <li>{@link WiTelemetry} and {@link AppRookTelemetry} share one registration per
 * context. Both lookups return {@link WiTelemetryPool} so they can also return a
 * legacy instance. {@link AppRookTelemetryPool} accepts existing producer settings.</li>
 * <li>{@link AppRookTelemetryConfig} extends {@link WiTelemetryConfig}. Keep the JSON
 * keys {@code wiTelemetryConfig} and {@code telemetryConfig} in existing configurations.</li>
 * <li>{@link AppRookTelemetryType} exposes the {@link WiTelemetryType} constants.
 * Use the enum for switches and enum collections.</li>
 * <li>{@link AppRookTelemetryJson} and {@link WiTelemetryJson} share the same JSON
 * format. {@link AppRookTelemetryBatch} extends {@link WiTelemetryBatch} and keeps
 * a list of {@link WiTelemetryMessage} that also accepts {@link AppRookTelemetryMessage}.</li>
 * <li>{@link AppRookTelemetryTopics} retains the {@link WiTelemetryTopics} addresses.
 * {@link AppRookClusterTelemetryProducer} delegates to {@link WiClusterTelemetryProducer}.</li>
 * </ul>
 * Java object streams record the concrete class name. Keep writing legacy classes
 * while readers still run a version without the AppRook subclasses.
 */
package com.approok.core.telemetry;
