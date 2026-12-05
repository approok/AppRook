package com.approok.management;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import java.util.function.ToLongFunction;
import java.util.stream.Stream;

import com.approok.core.app.AppRookApplication;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.NodeHealth;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommTimeoutException;
import com.approok.core.type.TcpMessageCode;
import com.approok.web.app.AbstractWebApplication;

/** Cluster membership and bounded, independent health probes from the management node. */
final class ClusterInspection {
	static final int PROBE_TIMEOUT_MS = 2000;
	static final int INVENTORY_REPORT_BYTES = 512 * 1024;
	private static final int SNAPSHOT_BATCH_SIZE = 4;
	private static final long CLOCK_TOLERANCE_MS = 5000;
	private final AppRookApplication app;

	ClusterInspection(AppRookApplication app) {
		this.app = app;
	}

	List<ClusterNode> members() {
		Cluster cluster = app.cluster();
		if (cluster == null) {
			return List.of(app);
		}
		return Stream.concat(Stream.of(app), cluster.getAllNodes().stream().filter(node -> !isLocal(node)))
				.sorted(Comparator.comparing(ClusterNode::id))
				.toList();
	}

	ClusterNode member(String id) {
		if (app.id().equals(id)) {
			return app;
		}
		return app.cluster() == null ? null : app.cluster().getNodeById(id);
	}

	JsonObject topology() {
		long observedAt = System.currentTimeMillis();
		Cluster cluster = app.cluster();
		var config = app.getClusterConfig();
		String name = cluster != null ? cluster.getName() : config == null ? null : config.getClusterName();
		var nodes = new JsonArray();
		var links = new JsonArray();
		for (ClusterNode member : members()) {
			JsonObject node = describe(member);
			nodes.add(node);
			if (!isLocal(member)) {
				links.add(new JsonObject().put("fromNodeId", app.id()).put("toNodeId", member.id())
						.put("state", node.getString("communication")));
			}
		}
		return new JsonObject().put("observedAt", observedAt).put("clusterName", name)
				.put("mode", cluster == null ? "standalone" : "clustered")
				.put("discoveryType", cluster == null ? null : cluster.getDiscoverySpi().getConfig().getDiscoveryType().name())
				.put("localNodeId", app.id()).put("nodes", nodes).put("links", links);
	}

	JsonObject describe(ClusterNode node) {
		boolean local = isLocal(node);
		var attributes = node.getAttributes();
		var socket = node.getComSocket();
		var endpoint = node.getParsedEndPointConfig();
		return new JsonObject().put("nodeId", node.id()).put("name", node.name())
				.put("role", node.nodeType() == null ? null : node.nodeType().name()).put("local", local)
				.put("addresses", node.addresses() == null ? List.of() : List.copyOf(node.addresses()))
				.put("httpDiscoveryServer", attributes != null && Boolean.TRUE.equals(attributes.get("isHttpDiscoveryServer")))
				.put("discoveryAddress", describeAddress(node.getDiscoveryAddress()))
				.put("communicationAddress", describeAddress(node.getComAddress()))
				.put("communication", local ? "local" : socket != null && socket.isActive() ? "connected" : "disconnected")
				.put("httpEndpoint", endpoint == null ? null : new JsonObject().put("host", endpoint.getString("host"))
						.put("port", node instanceof AbstractWebApplication web
								? Integer.valueOf(web.getEndPointConfig().getPort()) : endpoint.getInteger("port"))
						.put("rootPath", endpoint.getString("rootPath"))
						.put("tls", endpoint.getBoolean("ssl")));
	}

	private static JsonObject describeAddress(SocketAddress address) {
		if (address == null) {
			return null;
		}
		return address.isInetSocket() ? new JsonObject().put("host", address.host()).put("port", address.port())
				: new JsonObject().put("path", address.path());
	}

	boolean isLocal(ClusterNode node) {
		return app.id().equals(node.id());
	}

	CompletableFuture<List<Probe>> probeAll(List<ClusterNode> members) {
		return gather(members.stream().map(this::probe).toList());
	}

	static <T> CompletableFuture<List<T>> gather(List<CompletableFuture<T>> requests) {
		return CompletableFuture.allOf(requests.toArray(CompletableFuture<?>[]::new))
				.thenApply(ignored -> requests.stream().map(CompletableFuture::join).toList());
	}

	CompletableFuture<Probe> probe(ClusterNode target) {
		String id = target.id();
		long started = System.nanoTime();
		return request(target, NodeHealth.topic(id), new JsonObject(), body -> {
			NodeHealth runtime = Json.decodeValue(body, NodeHealth.class);
			if (runtime == null || !id.equals(runtime.nodeId()) || runtime.observedAt() <= 0
					|| runtime.uptimeMs() < 0 || runtime.availableProcessors() <= 0) {
				throw new IllegalArgumentException("Invalid node health response");
			}
			return runtime;
		}).handle((runtime, failure) -> new Probe(id, failure == null ? "healthy" : failureStatus(failure),
				System.currentTimeMillis(), NANOSECONDS.toMillis(System.nanoTime() - started), runtime));
	}

	static String failureStatus(Throwable failure) {
		if (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
		return failure instanceof TimeoutException || failure instanceof CommTimeoutException ? "timeout" : "unavailable";
	}

	<T> CompletableFuture<T> onWorker(java.util.function.Supplier<T> work) {
		return CompletableFuture.supplyAsync(work, action -> app.runOnWorker(ignored -> action.run()));
	}

	<T> CompletableFuture<List<T>> snapshotBatches(List<ClusterNode> members,
			Function<ClusterNode, CompletableFuture<T>> inspect) {
		var results = new ArrayList<T>(members.size());
		CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
		for (int offset = 0; offset < members.size(); offset += SNAPSHOT_BATCH_SIZE) {
			var batch = members.subList(offset, Math.min(members.size(), offset + SNAPSHOT_BATCH_SIZE));
			chain = chain.thenCompose(ignored -> gather(batch.stream().map(inspect).toList()).thenAccept(results::addAll));
		}
		return chain.thenApply(ignored -> List.copyOf(results));
	}

	<T> CompletableFuture<SnapshotResult<T>> snapshot(ClusterNode target, String topic, JsonObject query,
			long queriedAt, int maxBytes, Function<Buffer, T> decode, ToLongFunction<T> timestamp) {
		return request(target, topic, query, payload -> {
			if (payload == null || payload.length() == 0 || payload.length() > maxBytes) {
				throw new SnapshotFailure("report_size_limit", null);
			}
			return payload.getBytes();
		}).thenCompose(bytes -> onWorker(() -> {
			Buffer payload = Buffer.buffer(bytes);
			try {
				T sample = decode.apply(payload);
				long observedAt = timestamp.applyAsLong(sample);
				if (observedAt < queriedAt - CLOCK_TOLERANCE_MS || observedAt > System.currentTimeMillis() + CLOCK_TOLERANCE_MS) {
					throw new SnapshotFailure("stale_observation", observedAt);
				}
				return new SnapshotResult<>(sample, null, observedAt);
			} finally {
				payload.release();
			}
		})).handle((sample, failure) -> {
			if (failure == null) return sample;
			if (failure instanceof CompletionException && failure.getCause() != null) failure = failure.getCause();
			if (failure instanceof SnapshotFailure snapshot) {
				return new SnapshotResult<>(null, snapshot.reason, snapshot.observedAt);
			}
			return new SnapshotResult<>(null,
					failure instanceof IllegalArgumentException ? "invalid_observation" : failureStatus(failure), null);
		});
	}

	record SnapshotResult<T>(T sample, String reason, Long observedAt) {
		JsonObject issue(String section, String nodeId) {
			return new JsonObject().put("section", section).put("nodeId", nodeId).put("reason", reason)
					.put("observedAt", observedAt);
		}
	}

	static final class SnapshotFailure extends RuntimeException {
		private final String reason;
		private final Long observedAt;

		SnapshotFailure(String reason, Long observedAt) {
			this.reason = reason;
			this.observedAt = observedAt;
		}
	}

	<T> CompletableFuture<T> request(ClusterNode target, String topic, JsonObject body, Function<Buffer, T> decode) {
		var result = new CompletableFuture<T>().orTimeout(PROBE_TIMEOUT_MS, MILLISECONDS);
		try {
			if (isLocal(target)) {
				// A missing local consumer must not trigger cluster discovery.
				var handler = app.eventBus().getLocalConsumers().getByTopic(topic);
				if (handler == null) {
					throw new IllegalStateException("No local diagnostic consumer");
				}
				app.eventBus().requestNoneQueue(topic, body, message -> receive(result, message, decode));
			} else {
				var request = new EventBusMessage(body);
				request.setTopic(topic);
				request.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST);
				app.eventBus().send(target, request, PROBE_TIMEOUT_MS).onComplete(reply -> {
					if (reply.failed()) {
						result.completeExceptionally(reply.cause());
					} else {
						receive(result, reply.result(), decode);
					}
				});
			}
		} catch (Exception failure) {
			result.completeExceptionally(failure);
		}
		return result;
	}

	private static <T> void receive(CompletableFuture<T> result, AbstractInteractMessage message, Function<Buffer, T> decode) {
		if (result.isDone()) {
			return;
		}
		try {
			if (message.failed()) {
				result.completeExceptionally(message.cause());
			} else {
				Buffer payload = message.getPayload();
				try {
					result.complete(decode.apply(payload));
				} finally {
					if (payload != null) payload.release();
				}
			}
		} catch (Exception failure) {
			result.completeExceptionally(failure);
		}
	}

	/**
	 * Records a node health check, its elapsed time, and any returned runtime details.
	 */
	record Probe(String nodeId, String status, long checkedAt, long elapsedMs, NodeHealth runtime) {
		JsonObject toJson() {
			return new JsonObject().put("nodeId", nodeId).put("status", status).put("checkedAt", checkedAt)
					.put("elapsedMs", elapsedMs).put("runtime", runtime);
		}
	}
}
