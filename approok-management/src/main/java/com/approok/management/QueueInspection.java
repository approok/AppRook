package com.approok.management;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;

import com.approok.core.app.AppRookApplication;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.traffic.HistoryIdentity;
import com.approok.core.worker.QueueDiagnostics;
import com.approok.core.worker.QueueDiagnostics.NodeSample;
import com.approok.core.worker.QueueDiagnostics.QueueCacheSample;
import com.approok.core.worker.QueueDiagnostics.WorkerSample;

/** Collects queue registrations and preserves missing peer reports. */
final class QueueInspection {
	private final ClusterInspection cluster;

	QueueInspection(AppRookApplication app) {
		cluster = new ClusterInspection(app);
	}

	CompletableFuture<Inventory> inspect(Selection selection) {
		long observedAt = System.currentTimeMillis();
		var request = new JsonObject().put("cacheName", selection == null ? null : selection.cacheName)
				.put("workerId", selection == null ? null : selection.workerId);
		return ClusterInspection.gather(cluster.members().stream()
				.filter(node -> selection == null || selection.nodeId == null || selection.nodeId.equals(node.id()))
				.map(node -> cluster.request(node, QueueDiagnostics.topic(node.id()), request,
						body -> validate(node.id(), Json.decodeValue(body, NodeSample.class)))
						.handle((sample, failure) -> new Observation(node.id(),
								failure == null ? "ok" : ClusterInspection.failureStatus(failure), sample)))
				.toList()).thenApply(observations -> new Inventory(observedAt, observations));
	}

	CompletableFuture<Inventory> maintenance(MaintenanceImpact.Selection selection) {
		var request = new JsonObject();
		return cluster.snapshotBatches(selection.targets(), node -> cluster.snapshot(node, QueueDiagnostics.topic(node.id()),
				request, selection.queriedAt(), ClusterInspection.INVENTORY_REPORT_BYTES,
				body -> validate(node.id(), Json.decodeValue(body, NodeSample.class)), NodeSample::observedAt)
				.thenApply(result -> new Observation(node.id(), result.reason(), result.sample(), result.observedAt())))
				.thenCompose(observations -> cluster.onWorker(() -> new Inventory(selection.queriedAt(), observations)));
	}

	private static NodeSample validate(String nodeId, NodeSample sample) {
		if (sample == null || !nodeId.equals(sample.nodeId()) || sample.observedAt() <= 0
				|| sample.queueCaches() == null || sample.workers() == null
				|| sample.queueCaches().stream().anyMatch(queue -> queue == null || queue.name() == null || queue.mode() == null
						|| queue.storeNodeIds() == null || queue.storeNodeIds().stream().anyMatch(Objects::isNull))
				|| sample.workers().stream().anyMatch(worker -> worker == null || worker.instanceId() == null
						|| worker.name() == null || worker.mode() == null)) {
			throw new IllegalArgumentException("Invalid queue diagnostics response");
		}
		return sample;
	}

	/**
	 * Chooses the node, cache, and worker for a queue inspection.
	 */
	record Selection(String nodeId, String cacheName, String workerId) {
		static Selection parse(String id) {
			if (id == null) return null;
			String[] parts = id.split(":", 3);
			return switch (parts[0]) {
				case "LOCAL" -> parts.length == 3 && !parts[1].isEmpty() ? new Selection(parts[1], parts[2], null) : null;
				case "WORKER" -> parts.length == 3 && !parts[1].isEmpty() && !parts[2].isEmpty()
						? new Selection(parts[1], null, parts[2]) : null;
				case "PARTITIONED", "REPLICATED" -> parts.length >= 2 ? new Selection(null, id.substring(id.indexOf(':') + 1), null) : null;
				default -> null;
			};
		}
	}

	/**
	 * Holds one node's queue sample or its inspection failure status.
	 */
	private record Observation(String nodeId, String status, NodeSample sample, Long observedAt) {
		Observation(String nodeId, String status, NodeSample sample) { this(nodeId, status, sample, null); }
	}
	/**
	 * Records a queue cache and the time it was observed.
	 */
	private record RegisteredCache(long observedAt, QueueCacheSample queue) {}
	/**
	 * Records a worker and the node and time of its observation.
	 */
	private record RegisteredWorker(String nodeId, long observedAt, WorkerSample worker) {}
	private record StoreLoad(String id, QueueDiagnostics.Load load, long observedAt) {}

	/**
	 * Combines the known queue caches and worker observations.
	 */
	static final class Inventory {
		private final long observedAt;
		private final Map<String, Observation> nodes = new TreeMap<>();
		private final Map<String, Map<String, RegisteredCache>> queueCaches = new TreeMap<>();
		private final Map<String, RegisteredWorker> workers = new TreeMap<>();

		private Inventory(long observedAt, List<Observation> observations) {
			this.observedAt = observedAt;
			for (Observation observation : observations) {
				nodes.put(observation.nodeId, observation);
				NodeSample sample = observation.sample;
				if (sample == null) continue;
				for (QueueCacheSample queue : sample.queueCaches()) {
					String prefix = queue.localOnly() ? "LOCAL:" + sample.nodeId() + ":" : queue.mode().name() + ":";
					queueCaches.computeIfAbsent(prefix + queue.name(), ignored -> new TreeMap<>())
							.put(sample.nodeId(), new RegisteredCache(sample.observedAt(), queue));
				}
				for (WorkerSample worker : sample.workers()) {
					String id = "WORKER:" + sample.nodeId() + ":" + worker.instanceId();
					workers.put(id, new RegisteredWorker(sample.nodeId(), sample.observedAt(), worker));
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
			JsonArray result = new JsonArray();
			queueCaches.forEach((id, registrations) -> result.add(describeCache(id, registrations, false)));
			workers.forEach((id, worker) -> result.add(describeWorker(id, worker)));
			return result;
		}

		JsonObject detail(String id) {
			var worker = workers.get(id);
			if (worker != null) return describeWorker(id, worker);
			var cache = queueCaches.get(id);
			return cache == null ? null : describeCache(id, cache, true);
		}

		MaintenanceImpact.Section maintenanceSection(String selected, CacheInspection.Inventory backingCaches) {
			var section = new MaintenanceImpact.Section("queues", selected);
			for (var node : nodes.values()) {
				if (node.sample == null) section.issue(node.nodeId, node.status, node.observedAt);
			}
			queueCaches.forEach((id, reports) -> {
				long term = reports.values().stream().mapToLong(report -> report.queue.primaryTerm()).max().orElseThrow();
				var claims = new TreeSet<String>();
				var claimants = new TreeSet<String>();
				var stores = new TreeSet<String>();
				for (var report : reports.values()) {
					stores.addAll(report.queue.storeNodeIds());
					if (report.queue.primaryNodeId() != null) {
						claimants.add(report.queue.primaryNodeId());
						if (report.queue.primaryTerm() == term) claims.add(report.queue.primaryNodeId());
					}
				}
				if (!claimants.contains(selected) && !stores.contains(selected)) return;
				var row = describeCache(id, reports, false);
				String primaryRole = claims.contains(selected) ? claims.size() > 1 ? "primary_claim" : "primary"
						: claimants.contains(selected) ? "stale_primary_claim" : null;
				var roles = placementRoles(primaryRole, stores.contains(selected));
				var reasons = new ArrayList<String>();
				if (claims.size() > 1) reasons.add("primary_conflict");
				if (reports.values().stream().anyMatch(report -> report.queue.primaryTerm() != term
						|| !stores.equals(new TreeSet<>(report.queue.storeNodeIds())))) reasons.add("placement_views_differ");
				if (stores.stream().anyMatch(store -> !reports.containsKey(store) || reports.get(store).queue.depth() == null)) {
					reasons.add("stores_unobserved");
				}
				String source = row.getString("depthSourceNodeId");
				if (source == null) reasons.add("load_unavailable");
				if (selected.equals(source)) roles.add("load_source");
				section.row(maintenanceRow(row, roles, reasons, null, source == null ? null
						: HistoryIdentity.hash("queue-cache", id, source)));
			});

			var visibleWorkers = new TreeMap<String, JsonObject>();
			var workerLoads = new HashMap<String, StoreLoad>();
			var bestLoads = new HashMap<String, StoreLoad>();
			var conflicting = new HashSet<String>();
			workers.forEach((id, report) -> {
				var worker = report.worker;
				var load = worker.load();
				String source = load == null ? null : load.sourceNodeId();
				var placement = backingCaches.backingPlacement(report.nodeId, worker.mode().name(), worker.backingCacheName());
				boolean ownWorker = selected.equals(report.nodeId);
				if (!ownWorker && !selected.equals(source) && (placement == null || !placement.affects(selected))) return;
				var roles = placement == null ? new ArrayList<String>()
						: placementRoles(placement.primaryRole(selected), placement.stores().contains(selected));
				var reasons = new ArrayList<String>();
				if (ownWorker) roles.add("worker");
				if (selected.equals(source)) roles.add("load_source");
				if (placement == null) reasons.add("backing_placement_unobserved");
				else {
					if (placement.claims().size() > 1) reasons.add("primary_conflict");
					if (placement.divergent()) reasons.add("placement_views_differ");
				}
				var row = describeWorker(id, report).put("primaryNodeId", placement == null ? null : placement.primary())
						.put("storeNodeIds", placement == null ? List.of() : List.copyOf(placement.stores()));
				String loadId = null;
				if (source == null || source.isBlank() || worker.backingCacheName() == null || load.waiting() < 0 || load.running() < 0) {
					reasons.add("load_unavailable");
				} else {
					loadId = HistoryIdentity.hash("worker-cache", worker.mode().name(), worker.backingCacheName(), source);
					var candidate = new StoreLoad(loadId, load, report.observedAt);
					workerLoads.put(id, candidate);
					var previous = bestLoads.get(loadId);
					if (previous != null && !previous.load.equals(load)) conflicting.add(loadId);
					if (previous == null || previous.observedAt < candidate.observedAt) bestLoads.put(loadId, candidate);
				}
				visibleWorkers.put(id, maintenanceRow(row, roles, reasons, report.nodeId, loadId));
			});
			// Keep the best measurement on the first emitted row for a source so truncation cannot hide its owner.
			var emittedLoads = new HashSet<String>();
			visibleWorkers.forEach((id, row) -> {
				var ownLoad = workerLoads.get(id);
				var load = ownLoad == null ? null : bestLoads.get(ownLoad.id);
				boolean first = load != null && emittedLoads.add(load.id);
				row.remove("depth");
				row.put("waiting", first ? load.load.waiting() : null).put("running", first ? load.load.running() : null);
				if (first) row.put("loadObservedAt", load.observedAt);
				if (load != null && conflicting.contains(load.id)) row.getJsonArray("reasons").add("load_samples_differ");
				section.row(row);
			});
			return section;
		}

		private static ArrayList<String> placementRoles(String primaryRole, boolean store) {
			var roles = new ArrayList<String>();
			if (primaryRole != null) roles.add(primaryRole);
			if (store) roles.add("store");
			return roles;
		}

		private static JsonObject maintenanceRow(JsonObject row, List<String> roles, List<String> reasons,
				String workerId, String loadId) {
			return row.put("roles", roles).put("reasons", new JsonArray(reasons)).put("workerNodeId", workerId).put("loadId", loadId);
		}

		private JsonObject describeCache(String id, Map<String, RegisteredCache> registrations, boolean detail) {
			long term = registrations.values().stream().mapToLong(registration -> registration.queue.primaryTerm()).max().orElse(0);
			var claims = new TreeSet<String>();
			var stores = new TreeSet<String>();
			for (RegisteredCache registration : registrations.values()) {
				var queue = registration.queue;
				stores.addAll(queue.storeNodeIds());
				if (queue.primaryTerm() == term && queue.primaryNodeId() != null) claims.add(queue.primaryNodeId());
			}
			String primary = claims.size() == 1 ? claims.first() : null;
			var primaryReport = primary == null ? null : registrations.get(primary);
			String source = primaryReport != null && stores.contains(primary) && primaryReport.queue.depth() != null ? primary
					: stores.stream().filter(store -> registrations.containsKey(store) && registrations.get(store).queue.depth() != null)
							.findFirst().orElse(null);
			var metadata = primaryReport != null ? primaryReport : registrations.values().iterator().next();
			var queue = metadata.queue;
			Long depth = source == null ? null : registrations.get(source).queue.depth();
			var response = new JsonObject().put("id", id).put("kind", "QueueCache").put("name", queue.name())
					.put("mode", queue.mode().name()).put("scope", queue.localOnly() ? "node" : "cluster")
					.put("primaryNodeId", primary).put("storeNodeIds", List.copyOf(stores))
					.put("observedAt", source == null ? metadata.observedAt : registrations.get(source).observedAt)
					.put("depth", depth).put("depthSourceNodeId", source).put("loadStatus", source == null ? "unavailable" : "ok")
					.put("capacity", queue.capacity() == -1 ? null : queue.capacity()).put("overflowPolicy", queue.overflowPolicy())
					.put("parallelism", null).put("waiting", depth).put("running", null).put("completed", null).put("failed", null);
			if (detail) {
				var ids = new TreeSet<>(stores);
				ids.addAll(registrations.keySet());
				ids.addAll(claims);
				response.put("nodes", new JsonArray(ids.stream()
						.map(nodeId -> describeStore(nodeId, stores.contains(nodeId), registrations.get(nodeId))).toList()));
			}
			return response;
		}

		private JsonObject describeStore(String nodeId, boolean store, RegisteredCache report) {
			Observation node = nodes.get(nodeId);
			String status = report != null ? "ok" : node == null ? "not_member" : node.sample == null ? node.status : "not_present";
			return new JsonObject().put("nodeId", nodeId).put("store", store).put("status", status)
					.put("depth", report == null ? null : report.queue.depth())
					.put("observedAt", report == null ? null : report.observedAt);
		}

		private static JsonObject describeWorker(String id, RegisteredWorker report) {
			var worker = report.worker;
			var load = worker.load();
			return new JsonObject().put("id", id).put("kind", "QueueWorker").put("name", worker.name())
					.put("mode", worker.mode().name()).put("scope", "node")
					.put("nodeId", report.nodeId).put("observedAt", report.observedAt).put("backingCacheName", worker.backingCacheName())
					.put("depth", load == null ? null : load.waiting() + load.running())
					.put("depthSourceNodeId", load == null ? null : load.sourceNodeId())
					.put("loadStatus", load == null ? "unavailable" : "ok")
					.put("capacity", null).put("parallelism", worker.parallelism())
					.put("pollIntervalMs", worker.pollIntervalMs()).put("executionTimeoutMs", worker.executionTimeoutMs())
					.put("waiting", load == null ? null : load.waiting()).put("running", load == null ? null : load.running())
					.put("completed", worker.completed()).put("failed", worker.failed());
		}
	}
}
