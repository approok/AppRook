package com.approok.core.telemetry.payload;

import com.approok.core.type.NodeType;

/**
 * A cluster member as reported by the telemetry producer. The fields and time units
 * are inherited from {@link WiClusterNodeSnapshot}.
 */
public class AppRookClusterNodeSnapshot extends WiClusterNodeSnapshot {

	private static final long serialVersionUID = 1L;

	/** Creates an empty node snapshot. */
	public AppRookClusterNodeSnapshot() {
	}

	@Override
	public AppRookClusterNodeSnapshot setId(String id) {
		super.setId(id);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setName(String name) {
		super.setName(name);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setNodeType(NodeType nodeType) {
		super.setNodeType(nodeType);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setJoinTime(long joinTime) {
		super.setJoinTime(joinTime);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setLocal(boolean local) {
		super.setLocal(local);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setHttpDiscoveryServer(boolean httpDiscoveryServer) {
		super.setHttpDiscoveryServer(httpDiscoveryServer);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setHasHttpEndPoint(boolean hasHttpEndPoint) {
		super.setHasHttpEndPoint(hasHttpEndPoint);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setComSocketActive(boolean comSocketActive) {
		super.setComSocketActive(comSocketActive);
		return this;
	}

	@Override
	public AppRookClusterNodeSnapshot setHttpRootPath(String httpRootPath) {
		super.setHttpRootPath(httpRootPath);
		return this;
	}
}
