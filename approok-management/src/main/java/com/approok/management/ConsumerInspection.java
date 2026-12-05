package com.approok.management;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;

import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.eventbus.ConsumerDiagnostics;
import com.approok.core.eventbus.ConsumerDiagnostics.Binding;
import com.approok.core.eventbus.ConsumerDiagnostics.NodeSample;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/** Joins live consumer reports by topic and retains advertised bindings when a peer cannot respond. */
final class ConsumerInspection {
	private final ClusterInspection cluster;

	ConsumerInspection(AppRookApplication app) {
		cluster = new ClusterInspection(app);
	}

	CompletableFuture<Inventory> inspect(String topic) {
		return inspect(topic, cluster.members());
	}

	CompletableFuture<Inventory> inspectNode(ClusterNode node) {
		return inspect(null, List.of(node));
	}

	private CompletableFuture<Inventory> inspect(String topic, List<ClusterNode> targets) {
		long observedAt = System.currentTimeMillis();
		var request = new JsonObject().put("topic", topic);
		return ClusterInspection.gather(targets.stream()
				.map(node -> cluster.request(node, ConsumerDiagnostics.topic(node.id()), request,
						body -> validate(node.id(), Json.decodeValue(body, NodeSample.class)))
						.handle((sample, failure) -> new Observation(node.id(), node.name(),
								failure == null ? "active" : ClusterInspection.failureStatus(failure), sample)))
				.toList()).thenApply(observations -> new Inventory(observedAt, observations));
	}

	CompletableFuture<MaintenanceImpact.Section> maintenance(MaintenanceImpact.Selection selection) {
		var request = new JsonObject().put("applicationOnly", true);
		return cluster.snapshotBatches(selection.targets(), node -> cluster.snapshot(node, ConsumerDiagnostics.topic(node.id()),
				request, selection.queriedAt(), ConsumerDiagnostics.MAINTENANCE_MAX_BYTES, body -> {
					var sample = validate(node.id(), Json.decodeValue(body, NodeSample.class));
					if (!Boolean.TRUE.equals(sample.applicationOnly())) {
						throw new ClusterInspection.SnapshotFailure("application_inventory_unsupported", sample.observedAt());
					}
					if (sample.bindings().stream().anyMatch(binding -> binding.clustered() == null)
							|| sample.maintenanceReasons().size() > 8
							|| sample.maintenanceReasons().stream().anyMatch(reason -> reason.length() > 64)) {
						throw new IllegalArgumentException("Invalid application consumer report");
					}
					return sample;
				}, NodeSample::observedAt).thenApply(result -> new Observation(node.id(), node.name(),
						result.reason(), result.sample(), result.observedAt())))
				.thenCompose(observations -> cluster.onWorker(() ->
						new Inventory(selection.queriedAt(), observations).maintenance(selection)));
	}

	private static NodeSample validate(String nodeId, NodeSample sample) {
		if (sample == null || !nodeId.equals(sample.nodeId()) || sample.observedAt() <= 0
				|| sample.bindings() == null || sample.advertised() == null
				|| sample.bindings().stream().anyMatch(binding -> binding == null || binding.consumerId() == null
						|| binding.topic() == null || binding.metrics() == null)
				|| sample.advertised().stream().anyMatch(record -> record == null)) {
			throw new IllegalArgumentException("Invalid consumer diagnostics response");
		}
		return sample;
	}

	/**
	 * Holds the consumer sample and collection status for one node.
	 */
	private record Observation(String nodeId, String name, String status, NodeSample sample, Long observedAt) {
		Observation(String nodeId, String name, String status, NodeSample sample) {
			this(nodeId, name, status, sample, null);
		}

		boolean bindingsIncomplete() {
			return sample == null || sample.bindingsIncomplete();
		}
	}

	/**
	 * Combines consumer observations for cluster inspection.
	 */
	static final class Inventory {
		private final long observedAt;
		private final Map<String, Observation> nodes = new TreeMap<>();
		private final Map<String, Map<String, List<Binding>>> topics = new TreeMap<>();

		private Inventory(long observedAt, List<Observation> observations) {
			this.observedAt = observedAt;
			for (Observation observation : observations) {
				nodes.put(observation.nodeId, observation);
				if (observation.sample == null) continue;
				for (Binding binding : observation.sample.bindings()) {
					topics.computeIfAbsent(binding.topic(), ignored -> new TreeMap<>())
							.computeIfAbsent(observation.nodeId, ignored -> new ArrayList<>()).add(binding);
				}
			}
			for (Observation observation : observations) {
				if (observation.sample == null) continue;
				for (var advertised : observation.sample.advertised()) {
					Observation member = nodes.get(advertised.nodeId());
					if (member != null && member.bindingsIncomplete()) {
						topics.computeIfAbsent(advertised.topic(), ignored -> new TreeMap<>())
								.putIfAbsent(advertised.nodeId(), List.of());
					}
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
			return new JsonArray(topics.keySet().stream().map(topic -> describe(topic, false)).toList());
		}

		JsonObject describe(String topic, boolean detail) {
			var attached = topics.get(topic);
			if (attached == null) return null;

			long activeNodes = attached.values().stream().filter(bindings -> !bindings.isEmpty()).count();
			List<Binding> bindings = attached.values().stream().flatMap(List::stream).toList();
			String status = activeNodes == 0 ? "unavailable" : activeNodes < attached.size() ? "partial" : "active";
			var response = new JsonObject().put("topic", topic).put("status", status)
					.put("nodeIds", List.copyOf(attached.keySet())).put("activeNodeCount", activeNodes)
					.put("registrationCount", bindings.size()).put("metrics", metrics(bindings));
			if (detail) {
				response.put("nodes", new JsonArray(attached.entrySet().stream().map(entry ->
						describeNode(nodes.get(entry.getKey()), entry.getValue())).toList()));
			}
			return response;
		}

		private MaintenanceImpact.Section maintenance(MaintenanceImpact.Selection selection) {
			var section = new MaintenanceImpact.Section("consumers", selection.nodeId());
			for (var node : nodes.values()) {
				if (node.sample == null) section.issue(node.nodeId, node.status, node.observedAt);
				else for (String reason : node.sample.maintenanceReasons()) section.issue(node.nodeId, reason, node.observedAt);
			}
			topics.forEach((topic, attached) -> {
				var bindings = attached.get(selection.nodeId());
				if (bindings == null) return;
				var local = bindings.stream().filter(binding -> !binding.clustered()).toList();
				if (!local.isEmpty()) section.row(maintenanceTopic(selection, topic, local, Map.of(), "local"));
				var clustered = bindings.stream().filter(Binding::clustered).toList();
				boolean advertised = bindings.isEmpty()
						&& attached.values().stream().flatMap(List::stream).anyMatch(Binding::clustered);
				if (!clustered.isEmpty() || advertised) section.row(maintenanceTopic(selection, topic, clustered, attached, "cluster"));
			});
			return section;
		}

		private JsonObject maintenanceTopic(MaintenanceImpact.Selection selection, String topic, List<Binding> bindings,
				Map<String, List<Binding>> attached, String scope) {
			var reasons = new LinkedHashSet<String>();
			var active = new ArrayList<String>();
			var reachable = new ArrayList<String>();
			var alternatives = new JsonArray();
			for (var entry : attached.entrySet()) {
				String id = entry.getKey();
				if (id.equals(selection.nodeId())) continue;
				var observation = nodes.get(id);
				String communication = selection.members().get(id).communication();
				long count = entry.getValue().stream().filter(Binding::clustered).count();
				if (count == 0) {
					if (!observation.bindingsIncomplete()) continue;
					reasons.add("alternative_unobserved");
				} else {
					active.add(id);
					if (!"disconnected".equals(communication)) reachable.add(id);
					if (observation.bindingsIncomplete()) reasons.add("alternative_registrations_incomplete");
				}
				alternatives.add(new JsonObject().put("nodeId", id).put("observedAt", observation.observedAt)
						.put("communication", communication).put("registrationCount", count == 0 ? null : count));
			}
			var selected = nodes.get(selection.nodeId());
			if (bindings.isEmpty()) reasons.add("selected_registration_unobserved");
			else if (selected.bindingsIncomplete()) reasons.add("selected_registrations_incomplete");
			Long inFlight = bindings.isEmpty() ? null
					: bindings.stream().mapToLong(binding -> Math.max(0, binding.metrics().received() - binding.metrics().processed())).sum();
			return new JsonObject().put("topic", topic).put("observedAt", selected.observedAt).put("scope", scope)
					.put("status", reasons.isEmpty() ? "observed" : "partial").put("reasons", List.copyOf(reasons))
					.put("selectedRegistrationCount", bindings.isEmpty() ? null : bindings.size()).put("selectedInFlightHandlers", inFlight)
					.put("activeAlternativeNodeIds", active).put("clusterReachableAlternativeNodeIds", reachable)
					.put("alternativeNodes", alternatives);
		}

		private static JsonObject describeNode(Observation node, List<Binding> bindings) {
			return new JsonObject().put("nodeId", node.nodeId).put("name", node.name).put("status", node.status)
					.put("observedAt", node.sample == null ? null : node.sample.observedAt()).put("metrics", metrics(bindings))
					.put("registrations", new JsonArray(bindings.stream().map(binding -> new JsonObject()
							.put("consumerId", binding.consumerId()).put("registeredAt", binding.registeredAt())
							.put("metrics", metrics(List.of(binding)))).toList()));
		}

		private static JsonObject metrics(List<Binding> bindings) {
			if (bindings.isEmpty()) return null;
			long received = 0, processed = 0, errors = 0, windowMessages = 0;
			long processingNanos = 0, maxProcessingNanos = 0, replies = 0, replyNanos = 0;
			for (Binding binding : bindings) {
				var metric = binding.metrics();
				received += metric.received();
				processed += metric.processed();
				errors += metric.errors();
				windowMessages += metric.messagesInWindow();
				processingNanos += metric.processingNanos();
				maxProcessingNanos = Math.max(maxProcessingNanos, metric.maxProcessingNanos());
				replies += metric.replies();
				replyNanos += metric.replyNanos();
			}
			int seconds = ConsumerDiagnostics.WINDOW_SECONDS;
			return new JsonObject().put("receivedMessages", received).put("processedMessages", processed)
					.put("errorCount", errors).put("inFlightHandlers", received - processed)
					.put("messagesInWindow", windowMessages).put("rateWindowSeconds", seconds)
					.put("messagesPerSecond", (double) windowMessages / seconds)
					.put("avgProcessingMs", processed == 0 ? null : processingNanos / (1_000_000.0 * processed))
					.put("maxProcessingMs", processed == 0 ? null : maxProcessingNanos / 1_000_000.0)
					.put("replyCount", replies).put("avgReplyMs", replies == 0 ? null : replyNanos / (1_000_000.0 * replies));
		}
	}
}
