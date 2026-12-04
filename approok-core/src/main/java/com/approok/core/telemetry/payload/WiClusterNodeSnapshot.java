package com.approok.core.telemetry.payload;

import java.io.Serializable;

import com.approok.core.type.NodeType;

/**
 * Mutable description of one member as observed by the producer. Connection and
 * locality flags describe that observation.
 */
public class WiClusterNodeSnapshot implements Serializable {

	/** Creates an empty node snapshot for later population. */
	public WiClusterNodeSnapshot() {
	}

	private static final long serialVersionUID = 1L;

	/** Identifier. */
	private String id;
	/** Name. */
	private String name;
	/** Cluster node type. */
	private NodeType nodeType;
	/** Cluster join timestamp in epoch milliseconds. */
	private long joinTime;
	/** Local. */
	private boolean local;
	/** HTTP discovery server. */
	private boolean httpDiscoveryServer;
	/** Has HTTP endpoint. */
	private boolean hasHttpEndPoint;
	/** Communication socket active. */
	private boolean comSocketActive;
	/** HTTP root path. */
	private String httpRootPath;

	/**
	 * Returns the node ID, possibly null.
	 * @return node ID, possibly null
	 */
	public String getId() {
		return id;
	}

	/**
	 * Sets the node ID.
	 * @param id node ID, possibly null
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setId(String id) {
		this.id = id;
		return this;
	}

	/**
	 * Returns the display name, possibly null.
	 * @return display name, possibly null
	 */
	public String getName() {
		return name;
	}

	/**
	 * Sets the display name.
	 * @param name display name, possibly null
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setName(String name) {
		this.name = name;
		return this;
	}

	/**
	 * Returns the node role, possibly null.
	 * @return node role, possibly null
	 */
	public NodeType getNodeType() {
		return nodeType;
	}

	/**
	 * Sets the node role.
	 * @param nodeType node role, possibly null
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setNodeType(NodeType nodeType) {
		this.nodeType = nodeType;
		return this;
	}

	/** {@return the node's join reading in nanoseconds on the originating JVM's monotonic clock} */
	public long getJoinTime() {
		return joinTime;
	}

	/**
	 * Records the reading carried by the node metadata.
	 * @param joinTime join reading in nanoseconds, relative to the originating JVM's clock
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setJoinTime(long joinTime) {
		this.joinTime = joinTime;
		return this;
	}

	/** {@return true if the member was local to the reporting node} */
	public boolean isLocal() {
		return local;
	}

	/**
	 * Records the observation in the snapshot.
	 * @param local true if the member was local to the reporting node
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setLocal(boolean local) {
		this.local = local;
		return this;
	}

	/** {@return true if the member advertised itself as an HTTP discovery server} */
	public boolean isHttpDiscoveryServer() {
		return httpDiscoveryServer;
	}

	/**
	 * Records the observation in the snapshot.
	 * @param httpDiscoveryServer true if the member advertised itself as an HTTP discovery server
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setHttpDiscoveryServer(boolean httpDiscoveryServer) {
		this.httpDiscoveryServer = httpDiscoveryServer;
		return this;
	}

	/** {@return true if the member advertised an HTTP endpoint} */
	public boolean isHasHttpEndPoint() {
		return hasHttpEndPoint;
	}

	/**
	 * Records the observation in the snapshot.
	 * @param hasHttpEndPoint true if the member advertised an HTTP endpoint
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setHasHttpEndPoint(boolean hasHttpEndPoint) {
		this.hasHttpEndPoint = hasHttpEndPoint;
		return this;
	}

	/** {@return true if its communication socket was observed active} */
	public boolean isComSocketActive() {
		return comSocketActive;
	}

	/**
	 * Records the observation in the snapshot.
	 * @param comSocketActive true if its communication socket was observed active
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setComSocketActive(boolean comSocketActive) {
		this.comSocketActive = comSocketActive;
		return this;
	}

	/**
	 * Returns the advertised HTTP root path, or null if unavailable.
	 * @return advertised HTTP root path, or null if unavailable
	 */
	public String getHttpRootPath() {
		return httpRootPath;
	}

	/**
	 * Sets the advertised HTTP root path.
	 * @param httpRootPath advertised HTTP root path, or null if unavailable
	 * @return this snapshot
	 */
	public WiClusterNodeSnapshot setHttpRootPath(String httpRootPath) {
		this.httpRootPath = httpRootPath;
		return this;
	}
}