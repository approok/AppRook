/**
 * Point-in-time cluster views used by telemetry producers and consumers. Snapshot objects
 * carry values and can be serialized independently of the cluster services.
 * {@snippet :
 * import java.util.List;
 * import com.approok.core.telemetry.payload.WiClusterNodeSnapshot;
 * import com.approok.core.telemetry.payload.WiClusterSnapshotTelemetry;
 *
 * var node = new WiClusterNodeSnapshot().setId("node-1").setLocal(true);
 * var snapshot = new WiClusterSnapshotTelemetry()
 *         .setClusterName("orders").setTimestamp(System.currentTimeMillis())
 *         .setNodes(List.of(node));
 * }
 */
package com.approok.core.telemetry.payload;
