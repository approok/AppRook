package com.approok.management;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.eventbus.EventBus;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.NodeType;
import com.approok.web.http.route.GatewayMaintenanceObservation;
import com.approok.web.http.route.GatewayMaintenanceObservation.Route;
import com.approok.web.http.route.GatewayMaintenanceObservation.Snapshot;

/** Combines independent read-only observations against one Management membership view. */
final class MaintenanceImpact {
	private static final int MAX_MEMBERS = 24;
	private static final int MAX_GATEWAYS = 8;
	private static final int MAX_ROWS = 128;
	private static final int MAX_ISSUES = 96;
	private static final Set<String> GATEWAY_STATUSES = Set.of("observed", "partial", "not_applicable");
	private static final Set<String> ROUTE_STATES = Set.of("ready", "probe_eligible", "circuit_blocked", "stale",
			"withdrawn", "unknown", "listening", "not_listening");
	private final AppRookApplication app;
	private final ClusterInspection cluster;

	MaintenanceImpact(AppRookApplication app) {
		this.app = app;
		cluster = new ClusterInspection(app);
	}

	CompletableFuture<JsonObject> inspect(String selected, long queriedAt) {
		return cluster.onWorker(() -> capture(selected, queriedAt)).thenCompose(selection -> {
			if (selection == null) return CompletableFuture.completedFuture(null);
			var gateways = gateways(selection);
			var consumers = new ConsumerInspection(app).maintenance(selection);
			var queues = new QueueInspection(app).maintenance(selection);
			var caches = new CacheInspection(app).maintenance(selection);
			return CompletableFuture.allOf(gateways, consumers, queues, caches).thenCompose(ignored -> cluster.onWorker(() -> {
				var cacheInventory = caches.join();
				return assemble(selection, List.of(gateways.join(), consumers.join(),
						queues.join().maintenanceSection(selected, cacheInventory), cacheInventory.maintenanceSection(selected)));
			}));
		});
	}

	private Selection capture(String selected, long queriedAt) {
		var discovered = cluster.members();
		var chosen = discovered.stream().filter(node -> selected.equals(node.id())).findFirst().orElse(null);
		if (chosen == null) return null;
		var members = new LinkedHashMap<String, Member>();
		members.put(selected, member(chosen));
		for (var node : discovered) {
			if (members.size() == MAX_MEMBERS) break;
			if (node.nodeType() == NodeType.GatewayApp && !members.containsKey(node.id())) members.put(node.id(), member(node));
		}
		for (var node : discovered) {
			if (members.size() == MAX_MEMBERS) break;
			if (!members.containsKey(node.id())) members.put(node.id(), member(node));
		}
		var knownIds = new HashSet<String>();
		discovered.forEach(node -> knownIds.add(node.id()));
		return new Selection(selected, queriedAt, List.copyOf(members.values()), Map.copyOf(members),
				Set.copyOf(knownIds), knownIds.size() > members.size());
	}

	private Member member(ClusterNode node) {
		var socket = node.getComSocket();
		String communication = cluster.isLocal(node) ? "local" : socket != null && socket.isActive() ? "connected" : "disconnected";
		return new Member(node, node.name(), node.nodeType() == NodeType.GatewayApp,
				Boolean.TRUE.equals(node.attribute("hasHttpEndPoint")), communication);
	}

	private CompletableFuture<Section> gateways(Selection selection) {
		var candidates = selection.ordered.stream().filter(Member::gateway).toList();
		var targets = candidates.stream().limit(MAX_GATEWAYS).map(Member::node).toList();
		var selected = selection.members.get(selection.nodeId);
		var request = new JsonObject().put("nodeId", selection.nodeId).put("selectedIsGateway", selected.gateway)
				.put("endpointExpected", selected.endpointExpected);
		return cluster.snapshotBatches(targets, node -> cluster.snapshot(node, EventBus.gatewayRouteInspectionTopic(node.id()),
				request, selection.queriedAt, GatewayMaintenanceObservation.MAX_REPORT_BYTES,
				body -> validate(selection, node.id(), Json.decodeValue(body, Snapshot.class)), Snapshot::observedAt))
				.thenCompose(results -> cluster.onWorker(() -> {
					var section = new Section("gatewayRoutes", selection.nodeId);
					if (candidates.size() > MAX_GATEWAYS) section.issue(selection.nodeId, "gateway_limit", null);
					var observed = results.stream().map(ClusterInspection.SnapshotResult::sample).filter(Objects::nonNull).toList();
					boolean viewsDiffer = observed.size() > 1 && observed.stream().skip(1)
							.anyMatch(snapshot -> differentView(observed.getFirst(), snapshot));
					for (int i = 0; i < targets.size(); i++) {
						String id = targets.get(i).id();
						var result = results.get(i);
						var sample = result.sample();
						List<String> reasons = new ArrayList<>();
						if (sample == null) reasons.add(result.reason());
						else {
							reasons.addAll(sample.reasons());
							if (viewsDiffer) reasons.add("gateway_views_differ");
							if (sample.routes().stream().anyMatch(route ->
									!selection.knownIds.containsAll(route.remainingReadyNodeIds())
									|| !selection.knownIds.containsAll(route.probeEligibleNodeIds()))) {
								reasons.add("gateway_membership_differs");
							}
						}
						for (String reason : reasons) section.issue(id, reason, result.observedAt());
						var row = new JsonObject().put("gatewayNodeId", id).put("gatewayName", selection.members.get(id).name)
								.put("observedAt", result.observedAt()).put("status", sample == null ? "unavailable"
										: reasons.isEmpty() ? sample.status() : "partial")
								.put("reasons", reasons).put("selectedIsGateway", selected.gateway)
								.put("catalogInstance", sample == null ? null : sample.catalogInstance())
								.put("catalogRevision", sample == null ? null : sample.catalogRevision())
								.put("catalogObservedAt", sample == null ? null : sample.catalogObservedAt())
								.put("routes", sample == null ? List.of() : sample.routes());
						section.row(row, false);
					}
					return section;
				}));
	}

	private static JsonObject assemble(Selection selection, List<Section> sections) {
		var issues = new JsonArray();
		if (selection.truncated) {
			for (var section : sections) section.issue(selection.nodeId, "member_limit", null);
		}
		var response = new JsonObject().put("nodeId", selection.nodeId).put("queriedAt", selection.queriedAt);
		for (var section : sections) {
			for (var issue : section.issues) issues.add(issue);
			response.put(section.name, section.rows);
		}
		return response.put("partial", issues.size() != 0).put("issues", issues);
	}

	private static Snapshot validate(Selection selection, String gateway, Snapshot snapshot) {
		boolean gatewaySelected = selection.members.get(selection.nodeId).gateway;
		String role = !gatewaySelected ? "upstream" : gateway.equals(selection.nodeId) ? "ingress" : "other_gateway";
		if (snapshot == null || !gateway.equals(snapshot.gatewayNodeId()) || !selection.nodeId.equals(snapshot.nodeId())
				|| snapshot.observedAt() <= 0 || snapshot.selectedIsGateway() != gatewaySelected
				|| snapshot.status() == null || !GATEWAY_STATUSES.contains(snapshot.status())
				|| !boundedStrings(snapshot.reasons(), 16, 64) || snapshot.routes() == null
				|| snapshot.routes().size() > GatewayMaintenanceObservation.MAX_ROUTES
				|| snapshot.catalogInstance() != null && snapshot.catalogInstance().length() > 128
				|| snapshot.catalogRevision() != null && snapshot.catalogRevision() < 0
				|| snapshot.catalogObservedAt() != null && (snapshot.catalogObservedAt() <= 0 || snapshot.catalogObservedAt() > snapshot.observedAt())
				|| snapshot.routes().stream().anyMatch(route -> !validRoute(route, role, selection.nodeId))) {
			throw new IllegalArgumentException("Invalid Gateway route observation");
		}
		return snapshot;
	}

	private static boolean validRoute(Route route, String role, String selected) {
		if (route == null || route.path() == null || !route.path().startsWith("/")
				|| route.path().length() > GatewayMaintenanceObservation.MAX_PATH_LENGTH
				|| !("exact".equals(route.match()) || "prefix".equals(route.match()))
				|| !role.equals(route.selectedRole()) || route.selectedState() == null || !ROUTE_STATES.contains(route.selectedState())
				|| route.method() != null && (route.method().isBlank() || route.method().length() > 32)
				|| !boundedStrings(route.excludedMethods(), GatewayMaintenanceObservation.MAX_METHODS, 32)
				|| route.method() != null && !route.excludedMethods().isEmpty()
				|| !boundedStrings(route.reasons(), 16, 64)
				|| !boundedStrings(route.remainingReadyNodeIds(), GatewayMaintenanceObservation.MAX_TARGETS, 128)
				|| !boundedStrings(route.probeEligibleNodeIds(), GatewayMaintenanceObservation.MAX_TARGETS, 128)) return false;
		var targets = new HashSet<>(route.remainingReadyNodeIds());
		targets.addAll(route.probeEligibleNodeIds());
		return targets.size() == route.remainingReadyNodeIds().size() + route.probeEligibleNodeIds().size()
				&& targets.size() <= GatewayMaintenanceObservation.MAX_TARGETS && !targets.contains(selected);
	}

	private static boolean boundedStrings(List<String> values, int limit, int maxLength) {
		return values != null && values.size() <= limit
				&& values.stream().allMatch(value -> value != null && !value.isBlank() && value.length() <= maxLength);
	}

	private static boolean differentView(Snapshot first, Snapshot other) {
		if (!Objects.equals(first.catalogInstance(), other.catalogInstance()) || !Objects.equals(first.catalogRevision(), other.catalogRevision())
				|| first.routes().size() != other.routes().size()) return true;
		for (int i = 0; i < first.routes().size(); i++) {
			var a = first.routes().get(i);
			var b = other.routes().get(i);
			if (!a.path().equals(b.path()) || !a.match().equals(b.match()) || !Objects.equals(a.method(), b.method())
					|| !a.excludedMethods().equals(b.excludedMethods()) || !a.selectedState().equals(b.selectedState())
					|| !a.remainingReadyNodeIds().equals(b.remainingReadyNodeIds()) || !a.probeEligibleNodeIds().equals(b.probeEligibleNodeIds())) return true;
		}
		return false;
	}

	record Member(ClusterNode node, String name, boolean gateway, boolean endpointExpected, String communication) {}

	record Selection(String nodeId, long queriedAt, List<Member> ordered, Map<String, Member> members, Set<String> knownIds, boolean truncated) {
		List<ClusterNode> targets() { return ordered.stream().map(Member::node).toList(); }
	}

	static final class Section {
		private final String name;
		private final String selected;
		private final JsonArray rows = new JsonArray();
		private final Set<JsonObject> issues = new LinkedHashSet<>();

		Section(String name, String selected) {
			this.name = name;
			this.selected = selected;
		}

		void issue(String id, String reason, Long observedAt) {
			if (issues.size() == MAX_ISSUES - 1) {
				issues.add(new ClusterInspection.SnapshotResult<>(null, "issue_limit", null).issue(name, selected));
			}
			if (issues.size() < MAX_ISSUES) issues.add(new ClusterInspection.SnapshotResult<>(null, reason, observedAt).issue(name, id));
		}

		void row(JsonObject row) { row(row, true); }

		private void row(JsonObject row, boolean includeIssues) {
			if (rows.size() == MAX_ROWS) {
				issue(selected, "resource_limit", null);
				return;
			}
			rows.add(row);
			if (includeIssues) {
				for (String reason : row.getJsonArray("reasons").getList(String.class)) issue(selected, reason, row.getLong("observedAt"));
			}
		}
	}
}
