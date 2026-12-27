package com.approok.core.telemetry.payload;

import java.util.List;
import java.util.Map;

import com.approok.core.type.NodeType;

/**
 * A cluster observation compatible with {@link WiClusterSnapshotTelemetry}. The node
 * list can hold both legacy and AppRook snapshots.
 */
public class AppRookClusterSnapshotTelemetry extends WiClusterSnapshotTelemetry {

	private static final long serialVersionUID = 1L;

	/** Creates an empty cluster observation. */
	public AppRookClusterSnapshotTelemetry() {
	}

	@Override
	public AppRookClusterSnapshotTelemetry setClusterName(String clusterName) {
		super.setClusterName(clusterName);
		return this;
	}

	@Override
	public AppRookClusterSnapshotTelemetry setTimestamp(long timestamp) {
		super.setTimestamp(timestamp);
		return this;
	}

	@Override
	public AppRookClusterSnapshotTelemetry setNodeTypeCounts(Map<NodeType, Integer> nodeTypeCounts) {
		super.setNodeTypeCounts(nodeTypeCounts);
		return this;
	}

	@Override
	public AppRookClusterSnapshotTelemetry setNodes(List<WiClusterNodeSnapshot> nodes) {
		super.setNodes(nodes);
		return this;
	}
}
