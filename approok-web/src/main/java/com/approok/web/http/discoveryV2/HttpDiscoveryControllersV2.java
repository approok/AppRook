package com.approok.web.http.discoveryV2;

import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.web.HttpUtil;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.route.HttpRouter;

import com.approok.core.cluster.ClusterNode;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Central place for HTTP discovery server endpoints (V2).
 *
 * We keep routes + controller wiring here so {@link HttpDiscoveryV2} stays
 * focused on cluster logic. We'll add endpoints step-by-step.
 */
public final class HttpDiscoveryControllersV2 {

	/** Route discovery request. */
	public static final String ROUTE_DISCOVERY_REQUEST = "discoveryRequest";
	/** Route discovery get available communication port. */
	public static final String ROUTE_DISCOVERY_GET_AVAILABLE_COMM_PORT = "getAvailableCommPort";
	/** Route discovery join request. */
	public static final String ROUTE_DISCOVERY_JOIN_REQUEST = "joinRequest";
	/** Route discovery node left. */
	public static final String ROUTE_DISCOVERY_NODE_LEFT = "nodeLeft";
	/** Route discovery heartbeat. */
	public static final String ROUTE_DISCOVERY_HEARTBEAT = "heartbeat";
	/** Route discovery join status. */
	public static final String ROUTE_DISCOVERY_JOIN_STATUS = "joinStatus";

	private HttpDiscoveryControllersV2() {
	}

	/**
	 * Register discovery server routes into given router.
	 *
	 * @param context hosting AppRook context
	 * @param router router for this operation
	 * @param discovery discovery for this operation
	 */
	public static void register(Context context, HttpRouter router, HttpDiscoveryV2 discovery) {
		registerDiscoveryRequest(context, router);
		registerJoinRequest(context, router, discovery);
		registerJoinStatus(context, router, discovery);
	}

	private static void registerDiscoveryRequest(Context context, HttpRouter router) {
		router.route(ROUTE_DISCOVERY_REQUEST, ROUTE_DISCOVERY_REQUEST, "*", HttpMethod.POST)
				.handler((HttpRoutingContext routing) -> {
					try {
						Buffer bodyBuff = routing.getBody();
						JsonObject body = bodyBuff != null ? bodyBuff.toJsonObject() : new JsonObject();
						String clusterName = body.getString("clusterName");
						// optional hint for reconnect flows
						Boolean reconnect = body.getBoolean("reconnect");

						if (clusterName == null || !clusterName.equals(context.cluster().getName())) {
							HttpUtil.endResponse(routing.response(), HttpResponseStatus.BAD_REQUEST,
									new JsonObject().put("status", "failed").put("cause", "Invalid clusterName"));
							return;
						}

						HttpUtil.endResponse(routing.response(), HttpResponseStatus.OK,
								new JsonObject().put("status", "ok").put("reconnect", reconnect));
					} catch (Exception e) {
						HttpUtil.endResponse(routing.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
								new JsonObject().put("status", "failed").put("cause", e.getMessage()));
					}
				});
	}

	private static void registerJoinRequest(Context context, HttpRouter router, HttpDiscoveryV2 discovery) {
		router.route(ROUTE_DISCOVERY_JOIN_REQUEST, ROUTE_DISCOVERY_JOIN_REQUEST, "*", HttpMethod.POST)
				.handler((HttpRoutingContext routing) -> {
					try {
						Buffer bodyBuff = routing.getBody();
						String raw = bodyBuff != null ? bodyBuff.toString() : "[]";
						com.approok.core.json.JsonArray req = new com.approok.core.json.JsonArray(raw);

						if (req.size() == 0) {
							HttpUtil.endResponse(routing.response(), HttpResponseStatus.BAD_REQUEST,
									new JsonObject().put("status", "failed").put("cause", "Empty joinRequest"));
							return;
						}

						JsonObject entry = req.getJsonObject(0);
						String clusterName = entry != null ? entry.getString("clusterName") : null;
						if (clusterName == null || !clusterName.equals(context.cluster().getName())) {
							HttpUtil.endResponse(routing.response(), HttpResponseStatus.NOT_ACCEPTABLE,
									"Invalid cluster name");
							return;
						}

						// Detect reconnect hint from join entry
						boolean reconnect = false;
						try {
							reconnect = entry != null && Boolean.TRUE.equals(entry.getBoolean("reconnect"));
						} catch (Exception ignore) {
						}

						if (reconnect) {
							// Reconnect path: skip join queue entirely.
							// Refresh membership, return FULL member list (so client can re-mesh all nodes),
							// then broadcast the reconnecting node to all existing peers.
							String nodeId = entry != null ? entry.getString("id") : null;

							ClusterNode joiningNode = null;
							try {
								joiningNode = ClusterNode.fromJson(entry);
							} catch (Exception ignore) {
							}
							if (joiningNode != null) {
								final ClusterNode jn = joiningNode;
								discovery.joinCluster(jn, false, jr -> {
									// best-effort membership refresh
								});
							}

							// Full member list — client will mesh to all nodes, not just discovery.
							com.approok.core.json.JsonArray members;
							try {
								members = discovery.generateJoinRequest(false);
							} catch (Exception e) {
								members = new com.approok.core.json.JsonArray();
							}

							// Broadcast the reconnecting node to all existing peers so they can
							// accept the incoming comm socket from this node.
							if (nodeId != null) {
								try {
									discovery.broadcastJoinToExistingNodes(nodeId);
								} catch (Exception ignore) {
								}
							}

							// Synthetic token — not queued, client won't poll joinStatus.
							String syntheticToken = "reconnect-" + (nodeId != null ? nodeId : "unknown")
									+ "-" + System.currentTimeMillis();
							JsonObject resp = new JsonObject()
									.put("status", "accepted")
									.put("token", syntheticToken)
									.put("members", members);
							HttpUtil.endResponse(routing.response(), HttpResponseStatus.ACCEPTED, resp);
							return;
						}

						// Normal join path: mark entry, register membership, enqueue token
						try {
							if (entry != null) {
								entry.put("_reconnect", false);
							}
						} catch (Exception ignore) {
						}

						// Register joining node into cluster membership (server-side only)
						ClusterNode joiningNode = null;
						try {
							joiningNode = ClusterNode.fromJson(entry);
						} catch (Exception ignore) {
						}
						if (joiningNode != null) {
							final ClusterNode jn = joiningNode;
							discovery.joinCluster(jn, false, jr -> {
								// even if joinCluster fails, continue token flow (it will fail later anyway)
							});
						}

						String token = discovery.enqueueJoinRequest(entry);

						JsonObject resp = new JsonObject().put("status", "accepted").put("token", token);
						// If it's this node's turn immediately, also return member list so it can start mesh
						if (discovery.isJoinActive(token)) {
							try {
								resp.put("members", discovery.generateJoinRequest(false));
							} catch (Exception e) {
								resp.put("membersError", e.getMessage());
							}
						}

						HttpUtil.endResponse(routing.response(), HttpResponseStatus.ACCEPTED, resp);
					} catch (Exception e) {
						HttpUtil.endResponse(routing.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
								new JsonObject().put("status", "failed").put("cause", e.getMessage()));
					}
				});
	}

	private static void registerJoinStatus(Context context, HttpRouter router, HttpDiscoveryV2 discovery) {
		router.route(ROUTE_DISCOVERY_JOIN_STATUS, ROUTE_DISCOVERY_JOIN_STATUS, "*", HttpMethod.POST)
				.handler((HttpRoutingContext routing) -> {
					try {
						Buffer bodyBuff = routing.getBody();
						JsonObject body = bodyBuff != null ? bodyBuff.toJsonObject() : new JsonObject();
						String token = body.getString("token");
						if (token == null || token.isEmpty()) {
							HttpUtil.endResponse(routing.response(), HttpResponseStatus.BAD_REQUEST,
									new JsonObject().put("status", "failed").put("cause", "token is required"));
							return;
						}

						JsonObject status = discovery.getJoinStatus(token);
						if (status == null) {
							HttpUtil.endResponse(routing.response(), HttpResponseStatus.NOT_FOUND,
									new JsonObject().put("status", "failed").put("cause", "token not found"));
							return;
						}

						HttpResponseStatus httpStatus = HttpResponseStatus.OK;
						String s = status.getString("status");
						if ("pending".equalsIgnoreCase(s) || "connecting".equalsIgnoreCase(s)) {
							httpStatus = HttpResponseStatus.ACCEPTED;
						}

						HttpUtil.endResponse(routing.response(), httpStatus, status);
					} catch (Exception e) {
						HttpUtil.endResponse(routing.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
								new JsonObject().put("status", "failed").put("cause", e.getMessage()));
					}
				});
	}
}