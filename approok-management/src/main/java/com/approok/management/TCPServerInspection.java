package com.approok.management;

import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.tcp.TCPServerDiagnostics;
import com.approok.core.socket.tcp.TCPServerDiagnostics.ListenerSample;
import com.approok.core.socket.tcp.TCPServerDiagnostics.NodeSample;

/** Reads TCP listener samples from the current cluster members. */
final class TCPServerInspection {
	private final ClusterInspection cluster;

	TCPServerInspection(AppRookApplication app) {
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
				cluster.request(node, TCPServerDiagnostics.topic(node.id()), selection,
						body -> validate(node.id(), listenerId, Json.decodeValue(body, NodeSample.class)))
						.handle((sample, failure) -> new Observation(node.id(), node.name(), sample,
								failure == null ? null : ClusterInspection.failureStatus(failure))))
				.toList()).thenApply(observations -> new Inventory(observedAt, observations));
	}

	private static NodeSample validate(String nodeId, String listenerId, NodeSample sample) {
		if (sample == null || !nodeId.equals(sample.nodeId()) || sample.observedAt() <= 0
				|| sample.listeners() == null || sample.listeners().stream().anyMatch(listener -> listener == null
						|| listener.listenerId() == null || listener.kind() == null || listener.state() == null
						|| (listenerId != null && !listenerId.equals(listener.listenerId())))) {
			throw new IllegalArgumentException("Invalid TCP listener diagnostics response");
		}
		return sample;
	}

	/**
	 * Holds a node's TCP listener sample or its inspection failure status.
	 */
	private record Observation(String nodeId, String nodeName, NodeSample sample, String failureStatus) {}

	/**
	 * Collects the TCP listener observations from one inspection pass.
	 */
	record Inventory(long observedAt, List<Observation> observations) {
		boolean partial() {
			return observations.stream().anyMatch(node -> node.sample == null);
		}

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
		int seconds = TCPServerDiagnostics.RATE_WINDOW_SECONDS;
		var errors = new JsonObject().put("bind", listener.bindErrors()).put("tlsHandshake", listener.tlsHandshakeErrors())
				.put("channel", listener.channelErrors()).put("message", listener.messageErrors()).put("write", listener.writeErrors());
		long errorCount = listener.bindErrors() + listener.tlsHandshakeErrors() + listener.channelErrors()
				+ listener.messageErrors() + listener.writeErrors();
		var configured = listener.configuredAddress();
		return new JsonObject().put("id", node.nodeId + ":" + listener.listenerId()).put("listenerId", listener.listenerId())
				.put("nodeId", node.nodeId).put("nodeName", node.nodeName)
				.put("kind", listener.kind().name().toLowerCase(Locale.ROOT)).put("state", listener.state()).put("tls", listener.tls())
				.put("historyKey", configured == null ? null : WorkloadIdentity.listener("tcp", listener.kind().name(), listener.tls(), null,
						configured.host(), configured.port(), configured.path()))
				.put("configuredAddress", listener.configuredAddress()).put("boundAddress", listener.boundAddress())
				.put("address", listener.boundAddress() == null ? listener.configuredAddress() : listener.boundAddress())
				.put("observedAt", node.sample.observedAt()).put("startedAt", listener.startedAt()).put("endedAt", listener.endedAt())
				.put("activeConnections", listener.activeConnections()).put("openedConnections", listener.openedConnections())
				.put("closedConnections", listener.closedConnections()).put("rateWindowSeconds", seconds)
				.put("opensInWindow", listener.opensInWindow()).put("closesInWindow", listener.closesInWindow())
				.put("opensPerSecond", (double) listener.opensInWindow() / seconds)
				.put("closesPerSecond", (double) listener.closesInWindow() / seconds)
				.put("bytesRead", listener.bytesRead()).put("bytesWritten", listener.bytesWritten())
				.put("errorCount", errorCount).put("errors", errors);
	}
}
