package com.approok.management;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.http.HttpServerDiagnostics;
import com.approok.core.socket.http.HttpServerDiagnostics.ListenerSample;
import com.approok.core.socket.http.HttpServerDiagnostics.NodeSample;

/** Collects HTTP listener samples from the selected cluster members. */
final class HttpServerInspection {
	private final ClusterInspection cluster;

	HttpServerInspection(AppRookApplication app) {
		cluster = new ClusterInspection(app);
	}

	CompletableFuture<Inventory> inspect(String nodeId, String listenerId) {
		List<ClusterNode> targets;
		if (nodeId == null) {
			targets = cluster.members();
		} else {
			var node = cluster.member(nodeId);
			targets = node == null ? List.of() : List.of(node);
		}
		return inspect(targets, listenerId);
	}

	CompletableFuture<Inventory> inspectNode(ClusterNode node) {
		return inspect(List.of(node), null);
	}

	private CompletableFuture<Inventory> inspect(List<ClusterNode> targets, String listenerId) {
		long observedAt = System.currentTimeMillis();
		var selection = new JsonObject().put("listenerId", listenerId);
		return ClusterInspection.gather(targets.stream().map(node ->
				cluster.request(node, HttpServerDiagnostics.topic(node.id()), selection,
						body -> validate(node.id(), listenerId, Json.decodeValue(body, NodeSample.class)))
						.handle((sample, failure) -> new Observation(node.id(), node.name(), sample,
								failure == null ? null : ClusterInspection.failureStatus(failure))))
				.toList()).thenApply(observations -> new Inventory(observedAt, observations));
	}

	private static NodeSample validate(String nodeId, String listenerId, NodeSample sample) {
		if (sample == null || !nodeId.equals(sample.nodeId()) || sample.observedAt() <= 0
				|| sample.listeners() == null || sample.listeners().stream().anyMatch(listener -> listener == null
						|| listener.listenerId() == null || listener.kind() == null || listener.state() == null
						|| listener.statusCodes() == null
						|| (listenerId != null && !listenerId.equals(listener.listenerId())))) {
			throw new IllegalArgumentException("Invalid HTTP listener diagnostics response");
		}
		return sample;
	}

	/**
	 * Holds one node's HTTP listener sample or the failure status from its inspection.
	 */
	private record Observation(String nodeId, String nodeName, NodeSample sample, String failureStatus) {}

	/**
	 * Collects the HTTP listener observations from one inspection pass.
	 */
	record Inventory(long observedAt, List<Observation> observations) {
		JsonObject envelope() {
			var unobserved = new JsonArray(observations.stream().filter(node -> node.sample == null)
					.map(node -> new JsonObject().put("nodeId", node.nodeId).put("status", node.failureStatus)).toList());
			return new JsonObject().put("observedAt", observedAt).put("partial", unobserved.size() != 0)
					.put("unobservedNodes", unobserved);
		}

		JsonArray servers() {
			return new JsonArray(observations.stream().filter(node -> node.sample != null).flatMap(node ->
					node.sample.listeners().stream().map(listener -> describe(node, listener))).toList());
		}
	}

	private static JsonObject describe(Observation node, ListenerSample listener) {
		int seconds = HttpServerDiagnostics.RATE_WINDOW_SECONDS;
		long completed = listener.completedRequests();
		long aborted = listener.abortedRequests();
		var statusCodes = new JsonObject();
		listener.statusCodes().forEach((code, count) -> statusCodes.put(code.toString(), count));
		var configured = listener.configuredAddress();
		return new JsonObject().put("id", node.nodeId + ":" + listener.listenerId()).put("listenerId", listener.listenerId())
				.put("nodeId", node.nodeId).put("nodeName", node.nodeName)
				.put("kind", listener.kind().name().toLowerCase(Locale.ROOT)).put("state", listener.state())
				.put("tls", listener.tls()).put("rootPath", listener.rootPath()).put("bindErrors", listener.bindErrors())
				.put("historyKey", configured == null ? null : WorkloadIdentity.listener("http", listener.kind().name(), listener.tls(), listener.rootPath(),
						configured.host(), configured.port(), configured.path()))
				.put("configuredAddress", listener.configuredAddress()).put("boundAddress", listener.boundAddress())
				.put("address", listener.boundAddress() == null ? listener.configuredAddress() : listener.boundAddress())
				.put("observedAt", node.sample.observedAt()).put("startedAt", listener.startedAt()).put("endedAt", listener.endedAt())
				.put("requests", listener.requests()).put("completedRequests", completed).put("abortedRequests", aborted)
				.put("inFlightRequests", listener.requests() - completed - aborted)
				.put("rateWindowSeconds", seconds).put("requestsInWindow", listener.requestsInWindow())
				.put("requestsPerSecond", (double) listener.requestsInWindow() / seconds).put("statusCodes", statusCodes)
				.put("errorCount", listener.serverErrorResponses() + aborted)
				.put("clientErrorResponses", listener.clientErrorResponses()).put("serverErrorResponses", listener.serverErrorResponses())
				.put("avgResponseMs", completed == 0 ? null : listener.responseNanos() / (1_000_000.0 * completed))
				.put("maxResponseMs", completed == 0 ? null : listener.maxResponseNanos() / 1_000_000.0);
	}
}
