package com.approok.management;

import java.util.Locale;

import com.approok.core.cluster.ClusterNode;
import com.approok.core.traffic.HistoryIdentity;

/** History identities derived from configured endpoints. Process IDs still own raw counters. */
final class WorkloadIdentity {
	private WorkloadIdentity() {}

	static String node(ClusterNode node, boolean standalone) {
		String name = node.name();
		if (name == null || name.isBlank()) return null;
		var address = node.getComAddress();
		if (address == null) return standalone ? HistoryIdentity.hash("standalone", name) : null;
		return address.isInetSocket() ? endpoint("node", name, address.host(), address.port())
				: path("node", name, address.path());
	}

	static String listener(String type, String kind, boolean tls, String rootPath, String host, Integer port, String path) {
		return HistoryIdentity.listener(type, kind, tls, rootPath, host, port, path);
	}

	private static String endpoint(String type, String name, String host, Integer port) {
		if (host == null || host.isBlank() || port == null || port <= 0) return null;
		return HistoryIdentity.hash(type, name, host.toLowerCase(Locale.ROOT), Integer.toString(port));
	}

	private static String path(String type, String name, String path) {
		return path == null || path.isBlank() ? null : HistoryIdentity.hash(type, name, path);
	}
}
