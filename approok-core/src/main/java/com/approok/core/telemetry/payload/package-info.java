/**
 * Point-in-time cluster views used by telemetry producers and consumers. Snapshot objects
 * carry values and can be serialized independently of the cluster services.
 * {@snippet :
 * import java.util.List;
 * import com.approok.core.telemetry.payload.AppRookClusterNodeSnapshot;
 * import com.approok.core.telemetry.payload.AppRookClusterSnapshotTelemetry;
 *
 * var node = new AppRookClusterNodeSnapshot().setId("node-1").setLocal(true);
 * var snapshot = new AppRookClusterSnapshotTelemetry()
 *         .setClusterName("orders").setTimestamp(System.currentTimeMillis())
 *         .setNodes(List.of(node));
 * }
 * {@link AppRookClusterNodeSnapshot} extends {@link WiClusterNodeSnapshot} and
 * {@link AppRookClusterSnapshotTelemetry} extends {@link WiClusterSnapshotTelemetry}.
 * Keep the legacy element type when reading node lists that may contain either class.
 */
package com.approok.core.telemetry.payload;
