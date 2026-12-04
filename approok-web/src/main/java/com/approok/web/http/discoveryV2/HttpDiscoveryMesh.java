package com.approok.web.http.discoveryV2;

import java.util.ArrayList;
import java.util.List;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;

/**
 * Client-side mesh builder for HTTP discovery (V2).
 *
 * Responsible for opening comm sockets to all nodes in the given membership list
 * and reporting progress to the discovery server via {@link TcpMessageCode#TCP_DISCOVERY_MESH_STATUS}.
 */
class HttpDiscoveryMesh {

	private final HttpDiscoveryV2 discovery;
	private volatile int lastTotal;
	private volatile int lastSuccess;
	private volatile int lastFail;

	HttpDiscoveryMesh(HttpDiscoveryV2 discovery) {
		this.discovery = discovery;
	}

	int getLastTotal() {
		return lastTotal;
	}

	int getLastSuccess() {
		return lastSuccess;
	}

	int getLastFail() {
		return lastFail;
	}

	public void build(String token, JsonArray nodesArr, Handler<AsyncResult<Void>> handler) {
		try {
			List<ClusterNode> targets = parseTargets(nodesArr);


			List<ClusterNode> ordered = orderTargets(targets);

			int total = ordered.size();
			this.lastTotal = total;
			this.lastSuccess = 0;
			this.lastFail = 0;
			if (total == 0) {
				sendStatus(token, discovery.getContext().id(), 0, 0, 0, null, "success", null, true);
				handler.handle(Future.succeededFuture());
				return;
			}

			
			build0(token, ordered, 0, total, 0, 0, handler);
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	private List<ClusterNode> parseTargets(JsonArray nodesArr) {
		List<ClusterNode> targets = new ArrayList<>();
		for (int i = 0; i < nodesArr.size(); i++) {
			JsonObject jo = nodesArr.getJsonObject(i);
			if (jo == null) {
				continue;
			}
			ClusterNode n = ClusterNode.fromJson(jo);
			if (n == null || n.id() == null) {
				continue;
			}
		
			targets.add(n);
		}
		return targets;
	}

	private List<ClusterNode> orderTargets(List<ClusterNode> targets) {
		List<ClusterNode> ordered = new ArrayList<>();

		// Prefer discovery first if present (isHttpDiscoveryServer attribute)
		for (ClusterNode t : targets) {
			boolean isDisc = false;
			try {
				Object v = t.getAttributes() != null ? t.getAttributes().get("isHttpDiscoveryServer") : null;
				isDisc = v instanceof Boolean b && b;
			} catch (Exception ignore) {
			}
			if (isDisc) {
				ordered.add(t);
			}
		}

		for (ClusterNode t : targets) {
			boolean alreadyAdded = ordered.stream().anyMatch(x -> x.id().equals(t.id()));
			if (!alreadyAdded) {
				ordered.add(t);
			}
		}

		return ordered;
	}

	private void build0(String token, List<ClusterNode> ordered, int index, int total, int success, int fail,
			Handler<AsyncResult<Void>> handler) {
		if (index >= ordered.size()) {
			sendStatus(token, discovery.getContext().id(), total, success, fail, null, "success", null, true);
			handler.handle(Future.succeededFuture());
			return;
		}

		ClusterNode target = ordered.get(index);
		String targetId = target.id();

		// ensure membership map has all nodes from result
		try {
			discovery.cluster().getNodes().put(targetId, target);
		} catch (Exception ignore) {
		}

		try {
			discovery.createComSocket(target.getComAddress(), ar -> {
				int nextSuccess = success;
				int nextFail = fail;
				String nextLastStatus;
				String nextError;

				if (ar.succeeded()) {
					nextSuccess++;
					nextLastStatus = "success";
					nextError = null;
					try {
						target.setComSocket(ar.result());
						// IMPORTANT: register outbound comm client so leaveClosedNodes can map socket->nodeId.
						discovery.cluster().getCommunicationSpi().getCommClients().put(targetId, ar.result());
						if (!target.id().equals(discovery.getContext().id()) ) {
						
			
							discovery.cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, target);
						}
				
						
					} catch (Exception ignore) {
						ignore.printStackTrace();
					}

				} else {
					nextFail++;
					nextLastStatus = "fail";
					nextError = ar.cause() != null ? ar.cause().getMessage() : "unknown";
				}

				boolean done = (nextSuccess + nextFail) >= total;
				// Keep last-known counters for MESH_DONE log on the node.
				this.lastTotal = total;
				this.lastSuccess = nextSuccess;
				this.lastFail = nextFail;

				sendStatus(token, discovery.getContext().id(), total, nextSuccess, nextFail, targetId, nextLastStatus, nextError, done);
				
		
				build0(token, ordered, index + 1, total, nextSuccess, nextFail, handler);
			});
		} catch (Exception e) {
			int nextFail = fail + 1;
			String nextLastStatus = "fail";
			String nextError = e.getMessage();
			boolean done = (success + nextFail) >= total;
			sendStatus(token, discovery.getContext().id(), total, success, nextFail, targetId, nextLastStatus, nextError, done);
			build0(token, ordered, index + 1, total, success, nextFail, handler);
		}
	}

	private void sendStatus(String token, String nodeId, int total, int success, int fail, String lastTargetNodeId,
			String lastStatus, String error, boolean done) {
		try {
			JsonObject st = new JsonObject()
					.put("token", token)
					.put("nodeId", nodeId)
					.put("total", total)
					.put("success", success)
					.put("fail", fail)
					.put("lastTargetNodeId", lastTargetNodeId)
					.put("lastStatus", lastStatus)
					.put("error", error)
					.put("done", done);

			TCPMessage msg = new TCPMessage().setCode(TcpMessageCode.TCP_DISCOVERY_MESH_STATUS)
					.setNodeId(nodeId)
					.setPayload(Buffer.buffer(st));

			ClusterNode discoveryNode = findDiscoveryNode();
			if (discoveryNode == null || discoveryNode.getComSocket() == null) {
				discovery.getContext().logger().warn(
						"[HTTP-DISCOVERY-V2][MESH_STATUS] discovery socket not ready. token=" + token);
				return;
			}

			discovery.cluster().getCommunicationSpi().send(discoveryNode, msg, h -> {
				if (h.failed()) {
					discovery.getContext().logger().warn(
							"[HTTP-DISCOVERY-V2][MESH_STATUS] send failed -> " + h.cause());
				}
			});
		} catch (Exception e) {
			discovery.getContext().logger().warn(
					"[HTTP-DISCOVERY-V2][MESH_STATUS] build/send failed -> " + e.getMessage());
		}
	}

	private ClusterNode findDiscoveryNode() {
		try {
			for (ClusterNode n : discovery.cluster().getNodes().values()) {
				Object v = n.getAttributes() != null ? n.getAttributes().get("isHttpDiscoveryServer") : null;
				if (v instanceof Boolean b && b) {
					return n;
				}
			}
		} catch (Exception ignore) {
		}
		return null;
	}
}