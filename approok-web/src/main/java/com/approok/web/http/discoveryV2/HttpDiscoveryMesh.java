package com.approok.web.http.discoveryV2;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.TcpMessageCode;

/** Connects to announced members and reports progress to the current coordinator. */
class HttpDiscoveryMesh {
	private final HttpDiscoveryV2 discovery;
	private final List<TCPMessageSocket> opened = new ArrayList<>();
	private int lastTotal;
	private int lastSuccess;
	private int lastFail;

	HttpDiscoveryMesh(HttpDiscoveryV2 discovery) {
		this.discovery = discovery;
	}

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
				if (response.succeeded()) handler.handle(Future.succeededFuture());
				else handler.handle(Future.failedFuture(response.cause()));
			});
			return;
		}

		ClusterNode peer = targets.get(index);
		Handler<AsyncResult<Void>> connected = result -> {
			if (result.failed() && index == 0) {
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
			discovery.createComSocket(peer.getComAddress(), result -> {
				if (result.failed()) {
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

	private void report(String token, String coordinatorId, String targetId, Throwable error, boolean done,
			Handler<com.approok.core.message.AbstractInteractMessage> reply) {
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
			discovery.cluster().getCommunicationSpi().send(coordinator, message, reply);
		} catch (Exception failure) {
			if (reply != null) reply.handle(new TCPMessage(failure));
			else discovery.getContext().logger().error(failure);
		}
	}
}
