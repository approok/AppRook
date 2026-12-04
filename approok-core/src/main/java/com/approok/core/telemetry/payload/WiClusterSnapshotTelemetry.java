package com.approok.core.telemetry.payload;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.approok.core.type.NodeType;

/**
 * Mutable description of cluster membership at an observation time. The producer builds
 * member counts and the list separately. Treat the payload and its collections as read-only
 * once published.
 */
public class WiClusterSnapshotTelemetry implements Serializable {

	/** Creates telemetry state for collecting cluster snapshots. */
	public WiClusterSnapshotTelemetry() {
	}

	private static final long serialVersionUID = 1L;

	/** Cluster name. */
	private String clusterName;
	/** Timestamp. */
	private long timestamp;

	/**
	 * Count by nodeType.
	 */
	private Map<NodeType, Integer> nodeTypeCounts = new HashMap<>();

	/**
	 * Full node list (lightweight snapshots).
	 */
	private List<WiClusterNodeSnapshot> nodes = new ArrayList<>();

	/** {@return the name of the observed cluster, or null if unset} */
	public String getClusterName() {
		return clusterName;
	}

	/**
	 * Sets the cluster name.
	 * @param clusterName cluster name, possibly null
	 * @return this snapshot
	 */
	public WiClusterSnapshotTelemetry setClusterName(String clusterName) {
		this.clusterName = clusterName;
		return this;
	}

	/** {@return the observation time in Unix epoch milliseconds} */
	public long getTimestamp() {
		return timestamp;
	}

	/**
	 * Sets the observation time in Unix epoch milliseconds.
	 * @param timestamp observation time in Unix epoch milliseconds
	 * @return this snapshot
	 */
	public WiClusterSnapshotTelemetry setTimestamp(long timestamp) {
		this.timestamp = timestamp;
		return this;
	}

	/** {@return the backing map of counts by role} */
	public Map<NodeType, Integer> getNodeTypeCounts() {
		return nodeTypeCounts;
	}

	/**
	 * Stores the supplied collection by reference. A null input creates a new empty collection.
	 * @param nodeTypeCounts counts by node role
	 * @return this snapshot
	 */
	public WiClusterSnapshotTelemetry setNodeTypeCounts(Map<NodeType, Integer> nodeTypeCounts) {
		this.nodeTypeCounts = nodeTypeCounts != null ? nodeTypeCounts : new HashMap<>();
		return this;
	}

	/** {@return the backing list of observed members} */
	public List<WiClusterNodeSnapshot> getNodes() {
		return nodes;
	}

	/**
	 * Stores the supplied collection by reference. A null input creates a new empty collection.
	 * @param nodes observed members
	 * @return this snapshot
	 */
	public WiClusterSnapshotTelemetry setNodes(List<WiClusterNodeSnapshot> nodes) {
		this.nodes = nodes != null ? nodes : new ArrayList<>();
		return this;
	}
}
