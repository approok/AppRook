package com.approok.core.telemetry;

import java.util.EnumMap;
import java.util.Map;

import com.approok.core.Context;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.payload.WiClusterNodeSnapshot;
import com.approok.core.telemetry.payload.WiClusterSnapshotTelemetry;
import com.approok.core.type.NodeType;

/**
 * Produces cluster topology telemetry snapshots.
 *
 * Happy-path: periodically publishes a full snapshot (lightweight node list +
 * counts) into the local telemetry pool.
 */
public final class WiClusterTelemetryProducer {

	/** Telemetry ID. */
	public static final String TELEMETRY_ID = "cluster.snapshot";

	private WiClusterTelemetryProducer() {
	}

	/**
	 * Starts this cluster telemetry producer.
	 *
	 * @param ctx context for this operation
	 * @param pool pool for this operation
	 * @param initialDelayMs initial delay in milliseconds
	 * @param intervalMs interval in milliseconds
	 * @return the start result
	 */
	public static long start(Context ctx, WiTelemetryPool pool, long initialDelayMs, long intervalMs) {
		long first = Math.max(0, initialDelayMs);
		long every = Math.max(250, intervalMs);
		return ctx.periodic(t -> publishOnce(ctx, pool), first, every);
	}

	/**
	 * Publishes the once.
	 *
	 * @param ctx context for this operation
	 * @param pool pool for this operation
	 */
	public static void publishOnce(Context ctx, WiTelemetryPool pool) {
		try {
			if (ctx == null || pool == null) {
				return;
			}
			Cluster cluster = ctx.cluster();
			if (cluster == null) {
				return;
			}

			WiClusterSnapshotTelemetry snap = buildSnapshot(cluster);
			JsonObject payload = new JsonObject(Json.encode(snap));
			pool.publish(TELEMETRY_ID, WiTelemetryType.CLUSTER, payload);
		} catch (Exception ignore) {
			// must not break main flow
		}
	}

	private static WiClusterSnapshotTelemetry buildSnapshot(Cluster cluster) {
		WiClusterSnapshotTelemetry s = new WiClusterSnapshotTelemetry();
		s.setClusterName(cluster.getName());
		s.setTimestamp(System.currentTimeMillis());

		Map<NodeType, Integer> counts = new EnumMap<>(NodeType.class);
		for (NodeType nt : NodeType.values()) {
			counts.put(nt, 0);
		}

		for (ClusterNode n : cluster.getAllNodes()) {
			if (n == null) {
				continue;
			}
			NodeType nt = n.nodeType();
			if (nt != null) {
				counts.put(nt, counts.getOrDefault(nt, 0) + 1);
			}
			s.getNodes().add(toNodeSnapshot(cluster, n));
		}

		s.setNodeTypeCounts(counts);
		return s;
	}

	private static WiClusterNodeSnapshot toNodeSnapshot(Cluster cluster, ClusterNode n) {
		WiClusterNodeSnapshot ns = new WiClusterNodeSnapshot();
		ns.setId(n.id());
		ns.setName(n.getName());
		ns.setNodeType(n.nodeType());
		ns.setJoinTime(n.getJoinTime());
		ns.setLocal(cluster.getContext() != null && n.id() != null && n.id().equals(cluster.getContext().id()));

		boolean isDsc = false;
		boolean hasHttp = false;
		String rootPath = null;
		try {
			Object v = n.getAttributes() != null ? n.getAttributes().get("isHttpDiscoveryServer") : null;
			isDsc = v instanceof Boolean ? ((Boolean) v).booleanValue() : false;
		} catch (Exception ignore) {
		}
		try {
			Object v = n.getAttributes() != null ? n.getAttributes().get("hasHttpEndPoint") : null;
			hasHttp = v instanceof Boolean ? ((Boolean) v).booleanValue() : false;
		} catch (Exception ignore) {
		}
		try {
			Object ep = n.getAttributes() != null ? n.getAttributes().get("endPointConfiguration") : null;
			if (ep instanceof java.util.Map m) {
				Object rp = m.get("rootPath");
				rootPath = rp != null ? String.valueOf(rp) : null;
			}
		} catch (Exception ignore) {
		}

		ns.setHttpDiscoveryServer(isDsc);
		ns.setHasHttpEndPoint(hasHttp);
		ns.setHttpRootPath(rootPath);

		boolean active = false;
		try {
			active = n.getComSocket() != null && n.getComSocket().isActive();
		} catch (Exception ignore) {
		}
		ns.setComSocketActive(active);
		return ns;
	}
}