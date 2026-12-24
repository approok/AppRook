package com.approok.web.http.discoveryV2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.TcpMessageCode;
import com.approok.web.config.HttpDiscoveryServerConfig;
import io.netty.channel.ChannelFutureListener;

/** Connects to announced members and reports progress to the current coordinator. */
class HttpDiscoveryMesh {
	record Offer(String token, String members, HttpDiscoveryMembers.Member owner) {}

	static final String JOIN_TIMEOUT_MILLIS = "joinTimeoutMillis";
	private static final int MAX_REMOTE_JOIN_MILLIS = 120_000;

	private final HttpDiscoveryV2 discovery;
	private int confirmationTimeout;
	private Offer offer;
	private boolean retryable;
	private final List<TCPMessageSocket> opened = new ArrayList<>();
	private int lastTotal;
	private int lastSuccess;
	private int lastFail;

	HttpDiscoveryMesh(HttpDiscoveryV2 discovery, Offer retry) {
		this.discovery = discovery;
		this.offer = retry;
	}

	Offer retryOffer() { return retryable ? offer : null; }

	int getLastTotal() { return lastTotal; }
	int getLastSuccess() { return lastSuccess; }
	int getLastFail() { return lastFail; }

	void build(String token, JsonArray members, Handler<AsyncResult<Void>> handler) {
		try {
			var targets = new LinkedHashMap<String, ClusterNode>();
			for (int i = 0; i < members.size(); i++) {
				ClusterNode peer = ClusterNode.fromJson(members.getJsonObject(i));
				if (peer != null && peer.id() != null && !peer.id().equals(discovery.getContext().id())) {
					targets.putIfAbsent(peer.id(), peer);
				}
			}
			ClusterNode coordinator = targets.values().stream()
					.filter(node -> Boolean.TRUE.equals(node.attribute("isHttpDiscoveryServer")))
					.findFirst().orElseThrow(() -> new IllegalStateException("Discovery membership is missing its coordinator"));
			int timeout = discovery.authenticatedMesh()
					? confirmationTimeoutMillis(members, coordinator.id(),
							discovery.cluster().getCommunicationSpi().getConfig().getMessageResponseTimeout())
					: 0;
			offer = discovery.installMemberList(members, coordinator.id(), token, offer);
			confirmationTimeout = timeout;
			targets.remove(coordinator.id());
			targets.putFirst(coordinator.id(), coordinator);
			lastTotal = targets.size();
			connectNext(token, List.copyOf(targets.values()), 0, result -> {
				if (result.failed()) opened.forEach(TCPMessageSocket::close);
				handler.handle(result);
			});
		} catch (Exception failure) {
			handler.handle(Future.failedFuture(failure));
		}
	}

	private void connectNext(String token, List<ClusterNode> targets, int index, Handler<AsyncResult<Void>> handler) {
		if (index > 0 && !discovery.hasMeshConnection(targets.getFirst())) {
			handler.handle(Future.failedFuture("Discovery coordinator disconnected during join"));
			return;
		}
		if (index == targets.size()) {
			report(token, targets.getFirst().id(), null, null, true, response -> {
				if (!response.succeeded()) handler.handle(Future.failedFuture(response.cause()));
				else if (discovery.authenticatedMesh() && targets.stream().anyMatch(peer -> !discovery.hasMeshConnection(peer))) {
					handler.handle(Future.failedFuture("Discovery member disconnected during confirmation"));
				} else handler.handle(Future.succeededFuture());
			});
			return;
		}

		ClusterNode peer = targets.get(index);
		Handler<AsyncResult<Void>> connected = result -> {
			if (index == 0 && !retryable) offer = null;
			if (result.failed() && (index == 0 || discovery.authenticatedMesh())) {
				handler.handle(result);
				return;
			}
			if (result.succeeded()) lastSuccess++;
			else lastFail++;
			if (index + 1 < lastTotal) {
				report(token, targets.getFirst().id(), peer.id(), result.cause(), false, null);
			}
			connectNext(token, targets, index + 1, handler);
		};
		if (discovery.hasMeshConnection(peer)) {
			connected.handle(Future.succeededFuture());
		} else {
			discovery.connectMeshPeer(peer, index == 0, result -> {
				if (result.failed()) {
					// Only a failed coordinator dial can resume this offer, never a failed attach or report.
					retryable = index == 0 && offer != null && transportFailure(result.cause());
					connected.handle(Future.failedFuture(result.cause()));
					return;
				}
				opened.add(result.result());
				if (index > 0 && !discovery.hasMeshConnection(targets.getFirst())) {
					connected.handle(Future.failedFuture("Discovery coordinator disconnected during join"));
					return;
				}
				connected.handle(discovery.attachMeshConnection(peer, result.result()));
			});
		}
	}

	private static boolean transportFailure(Throwable cause) {
		return cause instanceof java.net.SocketException || cause instanceof java.net.SocketTimeoutException
				|| cause instanceof java.nio.channels.ClosedChannelException
				|| cause instanceof java.util.concurrent.TimeoutException
				|| cause != null && cause.getClass() == java.io.IOException.class && cause.getCause() == null;
	}

	private void report(String token, String coordinatorId, String targetId, Throwable error, boolean done,
			Handler<AbstractInteractMessage> reply) {
		try {
			ClusterNode coordinator = discovery.cluster().getNodeById(coordinatorId);
			if (coordinator == null || coordinator.getComSocket() == null || !coordinator.getComSocket().isActive()) {
				if (reply != null) reply.handle(new TCPMessage(new IllegalStateException("Discovery coordinator disconnected")));
				return;
			}
			var status = new JsonObject().put("token", token).put("nodeId", discovery.getContext().id())
					.put("total", lastTotal).put("success", lastSuccess).put("fail", lastFail)
					.put("lastTargetNodeId", targetId).put("lastStatus", error == null ? "success" : "fail")
					.put("error", error == null ? null : error.getMessage()).put("done", done);
			var payload = Buffer.buffer(status);
			TCPMessage message;
			try {
				message = new TCPMessage().setCode(TcpMessageCode.TCP_DISCOVERY_MESH_STATUS).setPayload(payload);
			} finally {
				payload.release();
			}
			if (done && discovery.authenticatedMesh()) confirmJoin(coordinator, message, token, reply);
			else discovery.cluster().getCommunicationSpi().send(coordinator, message, reply);
		} catch (Exception failure) {
			if (reply != null) reply.handle(new TCPMessage(failure));
			else discovery.getContext().logger().error(failure);
		}
	}

	// Validate before installing a generation. Use the value only after the HTTPS coordinator binding is verified.
	static int confirmationTimeoutMillis(JsonArray members, String coordinatorId, int localTimeout) {
		int timeout = (int) HttpDiscoveryServerConfig.DEFAULT_JOIN_TIMEOUT_MILLIS;
		for (int i = 0; i < members.size(); i++) {
			var row = members.getJsonObject(i);
			if (!row.containsKey(JOIN_TIMEOUT_MILLIS)) continue;
			Object value = row.getValue(JOIN_TIMEOUT_MILLIS);
			if (!coordinatorId.equals(row.getValue("id")) || !(value instanceof Integer || value instanceof Long)) {
				throw new IllegalArgumentException("Invalid Discovery join timeout");
			}
			long millis = ((Number) value).longValue();
			if (millis <= 0 || millis > Math.max(MAX_REMOTE_JOIN_MILLIS, localTimeout)) {
				throw new IllegalArgumentException("Discovery join timeout outside local bounds");
			}
			timeout = (int) millis;
		}
		return Math.max(localTimeout, timeout);
	}

	private void confirmJoin(ClusterNode coordinator, TCPMessage request, String token, Handler<AbstractInteractMessage> reply) {
		var socket = coordinator.getComSocket();
		var communication = discovery.cluster().getCommunicationSpi();

		var result = new CompletableFuture<AbstractInteractMessage>();
		ChannelFutureListener closed = ignored -> result.complete(new TCPMessage(
				new IllegalStateException("Discovery coordinator disconnected during confirmation")));
		communication.send(coordinator, request, confirmationTimeout, result::complete);
		socket.closeFuture().addListener(closed);
		result.thenAccept(response -> {
			socket.closeFuture().removeListener(closed);
			communication.cancelRequest(request.getId());
			if (response.succeeded()) {
				try {
					if (response.getCode() != TcpMessageCode.TCP_DISCOVERY_MESH_STATUS_ACK
							|| !request.getId().equals(response.getId()) || !coordinator.id().equals(response.getNodeId())
							|| socket != response.getSocket() || !socket.isActive() || coordinator.getComSocket() != socket
							|| discovery.cluster().getNodeById(coordinator.id()) != coordinator) {
						throw new IllegalStateException("Unexpected Discovery confirmation sender");
					}
					discovery.verifyMeshPeer(socket, coordinator.id(), true);
					var ack = HttpDiscoveryV2.readIdentityUpdate(response);
					if (!token.equals(ack.getValue("token")) || !discovery.getContext().id().equals(ack.getValue("nodeId"))
							|| !Boolean.TRUE.equals(ack.getValue("ok")) || !Boolean.TRUE.equals(ack.getValue("done"))) {
						throw new IllegalStateException("Unexpected Discovery confirmation");
					}
				} catch (Exception invalid) {
					response = new TCPMessage(invalid);
				}
			}
			reply.handle(response);
		});
	}
}
