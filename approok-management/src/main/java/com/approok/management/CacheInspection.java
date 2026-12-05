package com.approok.management;

import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;

import com.approok.cache.CacheDiagnostics;
import com.approok.cache.CacheDiagnostics.CacheSample;
import com.approok.cache.CacheDiagnostics.NodeSample;
import com.approok.core.app.AppRookApplication;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/** Combines per-node cache samples while preserving gaps in the cluster view. */
final class CacheInspection {
	private final ClusterInspection cluster;

	CacheInspection(AppRookApplication app) {
		cluster = new ClusterInspection(app);
	}

	CompletableFuture<Inventory> inspect(Selection selection) {
		long observedAt = System.currentTimeMillis();
		var requests = cluster.members().stream()
				.filter(node -> selection == null || selection.nodeId == null || selection.nodeId.equals(node.id()))
				.map(node -> cluster.request(node, CacheDiagnostics.topic(node.id()),
						new JsonObject().put("name", selection == null ? null : selection.name),
						payload -> validate(node.id(), Json.decodeValue(payload, NodeSample.class)))
						.handle((sample, failure) -> new Observation(node.id(),
								failure == null ? "ok" : ClusterInspection.failureStatus(failure), sample)))
				.toList();
		return ClusterInspection.gather(requests).thenApply(observations -> new Inventory(observedAt, observations));
	}

	CompletableFuture<Inventory> maintenance(MaintenanceImpact.Selection selection) {
		var request = new JsonObject();
		return cluster.snapshotBatches(selection.targets(), node -> cluster.snapshot(node, CacheDiagnostics.topic(node.id()),
				request, selection.queriedAt(), ClusterInspection.INVENTORY_REPORT_BYTES,
				body -> validate(node.id(), Json.decodeValue(body, NodeSample.class)), NodeSample::observedAt)
				.thenApply(result -> new Observation(node.id(), result.reason(), result.sample(), result.observedAt())))
				.thenCompose(observations -> cluster.onWorker(() -> new Inventory(selection.queriedAt(), observations)));
	}

	private static NodeSample validate(String nodeId, NodeSample sample) {
		if (sample == null || !nodeId.equals(sample.nodeId()) || sample.observedAt() <= 0 || sample.caches() == null
				|| sample.caches().stream().anyMatch(cache -> cache == null || cache.name() == null || cache.mode() == null
						|| cache.storeNodeIds() == null || cache.storeNodeIds().stream().anyMatch(Objects::isNull)
						|| cache.entryCount() != null && cache.entryCount() < 0
						|| cache.primaryTerm() < 0 || cache.pendingEntries() < 0 || cache.blockedEntries() < 0
						|| cache.blockedEntries() > cache.pendingEntries())) {
			throw new IllegalArgumentException("Invalid cache diagnostics response");
		}
		return sample;
	}

	/**
	 * Chooses a cache name and node for an inspection.
	 */
	record Selection(String nodeId, String name) {
		static Selection parse(String id) {
			if (id == null) return null;
			if (id.startsWith("LOCAL:")) {
				int end = id.indexOf(':', "LOCAL:".length());
				return end <= "LOCAL:".length() ? null : new Selection(id.substring("LOCAL:".length(), end), id.substring(end + 1));
			}
			if (id.startsWith("REPLICATED:") || id.startsWith("PARTITIONED:")) {
				return new Selection(null, id.substring(id.indexOf(':') + 1));
			}
			return null;
		}
	}

	/**
	 * Holds one node's cache snapshot or its inspection failure status.
	 */
	private record Observation(String nodeId, String status, NodeSample sample, Long observedAt) {
		Observation(String nodeId, String status, NodeSample sample) { this(nodeId, status, sample, null); }
	}
	/**
	 * Associates a cache reading with the node that supplied it.
	 */
	private record Replica(NodeSample source, CacheSample cache) {}
	record Placement(long term, TreeSet<String> claims, TreeSet<String> claimants, TreeSet<String> stores, boolean divergent) {
		String primary() { return claims.size() == 1 ? claims.first() : null; }
		boolean affects(String id) { return claimants.contains(id) || stores.contains(id); }
		String primaryRole(String id) {
			if (claims.contains(id)) return claims.size() > 1 ? "primary_claim" : "primary";
			return claimants.contains(id) ? "stale_primary_claim" : null;
		}
	}

	/**
	 * Combines cache observations from the selected cluster members.
	 */
	static final class Inventory {
		private final long observedAt;
		private final Map<String, Observation> nodes = new TreeMap<>();
		private final Map<String, Map<String, Replica>> caches = new TreeMap<>();

		private Inventory(long observedAt, List<Observation> observations) {
			this.observedAt = observedAt;
			for (Observation observation : observations) {
				nodes.put(observation.nodeId, observation);
				if (observation.sample == null) continue;
				for (CacheSample cache : observation.sample.caches()) {
					String prefix = cache.localOnly() ? "LOCAL:" + observation.nodeId + ":" : cache.mode().name() + ":";
					caches.computeIfAbsent(prefix + cache.name(), ignored -> new TreeMap<>())
							.put(observation.nodeId, new Replica(observation.sample, cache));
				}
			}
		}

		boolean partial() {
			return nodes.values().stream().anyMatch(node -> node.sample == null);
		}

		JsonObject envelope() {
			return new JsonObject().put("observedAt", observedAt).put("partial", partial())
					.put("unobservedNodes", new JsonArray(nodes.values().stream().filter(node -> node.sample == null)
							.map(node -> new JsonObject().put("nodeId", node.nodeId).put("status", node.status)).toList()));
		}

		JsonArray summaries() {
			return new JsonArray(caches.keySet().stream().map(id -> describe(id, false)).toList());
		}

		JsonObject describe(String id, boolean detail) {
			Map<String, Replica> replicas = caches.get(id);
			if (replicas == null) return null;
			return describe(id, detail, replicas, placement(replicas));
		}

		private static Placement placement(Map<String, Replica> replicas) {
			long term = replicas.values().stream().mapToLong(replica -> replica.cache.primaryTerm()).max().orElse(0);
			var claims = new TreeSet<String>();
			var claimants = new TreeSet<String>();
			var stores = new TreeSet<String>();
			var first = replicas.values().iterator().next().cache;
			var expectedStores = new TreeSet<>(first.storeNodeIds());
			boolean divergent = false;
			for (Replica replica : replicas.values()) {
				CacheSample sample = replica.cache;
				stores.addAll(sample.storeNodeIds());
				if (sample.primaryNodeId() != null) {
					claimants.add(sample.primaryNodeId());
					if (sample.primaryTerm() == term) claims.add(sample.primaryNodeId());
				}
				divergent |= sample.primaryTerm() != term || !expectedStores.equals(new TreeSet<>(sample.storeNodeIds()));
			}
			return new Placement(term, claims, claimants, stores, divergent);
		}

		Placement backingPlacement(String nodeId, String mode, String name) {
			var replicas = caches.get("LOCAL:" + nodeId + ":" + name);
			if (replicas == null) replicas = caches.get(mode + ":" + name);
			return replicas == null ? null : placement(replicas);
		}

		MaintenanceImpact.Section maintenanceSection(String selected) {
			var section = new MaintenanceImpact.Section("caches", selected);
			for (var node : nodes.values()) {
				if (node.sample == null) section.issue(node.nodeId, node.status, node.observedAt);
			}
			caches.forEach((id, replicas) -> {
				var placement = placement(replicas);
				if (!placement.affects(selected)) return;
				var detail = describe(id, false, replicas, placement);
				var selectedReplica = replicas.get(selected);
				var remaining = placement.stores.stream().filter(store -> !store.equals(selected) && measured(replicas.get(store))).toList();
				var reasons = new ArrayList<String>();
				var roles = new ArrayList<String>();
				String primaryRole = placement.primaryRole(selected);
				if (primaryRole != null) roles.add(primaryRole);
				if (placement.stores.contains(selected)) roles.add("store");
				if (placement.claims.size() > 1) reasons.add("primary_conflict");
				if (placement.divergent) reasons.add("placement_views_differ");
				if (placement.stores.stream().anyMatch(store -> !measured(replicas.get(store)))) reasons.add("stores_unobserved");
				if (!"node".equals(detail.getString("scope"))
						&& !"ready".equals(detail.getString("primaryState"))
						&& placement.claims.size() <= 1) reasons.add("primary_" + detail.getString("primaryState"));
				Long observedAt = selectedReplica == null
						? replicas.values().stream().mapToLong(replica -> replica.source.observedAt()).max().orElseThrow()
						: selectedReplica.source.observedAt();
				section.row(detail.put("observedAt", observedAt).put("roles", roles).put("reasons", reasons)
						.put("remainingObservedStoreNodeIds", remaining)
						.put("entryCount", selectedReplica == null ? null : selectedReplica.cache.entryCount()));
			});
			return section;
		}

		private static boolean measured(Replica replica) {
			return replica != null && replica.cache.entryCount() != null;
		}

		private JsonObject describe(String id, boolean detail, Map<String, Replica> replicas, Placement placement) {
			CacheSample first = replicas.values().iterator().next().cache;
			long term = placement.term;
			var claims = placement.claims;
			var stores = placement.stores;
			String primary = placement.primary();
			Replica primaryReplica = primary == null ? null : replicas.get(primary);
			CacheSample owner = primaryReplica == null ? null : primaryReplica.cache;
			if (owner != null && (owner.primaryTerm() != term || !primary.equals(owner.primaryNodeId()))) {
				owner = null;
			}
			String primaryState = claims.size() > 1 ? "conflict" : claims.isEmpty() ? "unknown"
					: owner == null ? "unavailable" : owner.primaryReady() ? "ready" : "not_ready";
			long measuredStores = stores.stream().map(replicas::get).filter(Inventory::measured).count();
			String replicationState;
			if (first.localOnly()) {
				replicationState = "not_applicable";
			} else if (owner != null && owner.blockedEntries() > 0) {
				replicationState = "blocked";
			} else if (!"ready".equals(primaryState) || stores.isEmpty() || measuredStores != stores.size()) {
				replicationState = "degraded";
			} else {
				replicationState = owner.pendingEntries() == 0 ? "idle" : "pending";
			}
			JsonObject response = new JsonObject().put("id", id).put("name", first.name()).put("mode", first.mode().name())
					.put("scope", first.localOnly() ? "node" : "cluster")
					.put("primaryNodeId", primary).put("primaryTerm", first.localOnly() ? null : term)
					.put("primaryState", primaryState).put("storeNodeIds", List.copyOf(stores))
					.put("measuredStoreNodes", measuredStores)
					.put("replication", new JsonObject().put("state", replicationState)
							.put("pendingEntries", first.localOnly() || owner == null ? null : owner.pendingEntries())
							.put("blockedEntries", first.localOnly() || owner == null ? null : owner.blockedEntries()));
			if (detail) {
				var ids = new TreeSet<>(stores);
				ids.addAll(replicas.keySet());
				ids.addAll(claims);
				response.put("nodes", new JsonArray(ids.stream()
						.map(nodeId -> describeNode(nodeId, primary, stores.contains(nodeId), replicas.get(nodeId))).toList()));
			}
			return response;
		}

		private JsonObject describeNode(String id, String primary, boolean store, Replica replica) {
			Observation node = nodes.get(id);
			String status = replica != null ? "ok" : node == null ? "not_member"
					: node.sample == null ? node.status : "not_present";
			CacheSample sample = replica == null ? null : replica.cache;
			return new JsonObject().put("nodeId", id).put("primary", id.equals(primary)).put("store", store)
					.put("status", status).put("observedAt", replica == null ? null : replica.source.observedAt())
					.put("entryCount", sample == null ? null : sample.entryCount())
					.put("durable", sample == null ? null : sample.durable())
					.put("pendingEntries", sample == null || sample.localOnly() ? null : sample.pendingEntries())
					.put("blockedEntries", sample == null || sample.localOnly() ? null : sample.blockedEntries());
		}
	}
}
