package com.approok.web.http.discoveryV2;

import javax.net.ssl.SSLPeerUnverifiedException;

import com.approok.core.Context;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.web.HttpUtil;
import com.approok.web.http.HttpHeaderValues;
import com.approok.web.http.HttpHeaders;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.route.HttpRouter;

import io.netty.channel.ChannelFuture;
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
		registerDiscoveryRequest(context, router, discovery);
		registerJoinRequest(context, router, discovery);
		registerJoinStatus(context, router, discovery);
	}

	private static void registerDiscoveryRequest(Context context, HttpRouter router, HttpDiscoveryV2 discovery) {
		router.route(ROUTE_DISCOVERY_REQUEST, ROUTE_DISCOVERY_REQUEST, "*", HttpMethod.POST)
				.handler((HttpRoutingContext routing) -> {
					try {
						discovery.peerUri(routing.response().getChannelContext().channel());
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
					} catch (SSLPeerUnverifiedException rejected) {
						routing.response().getChannelContext().close();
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
						JsonArray req = new JsonArray(raw);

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

						JsonObject response = discovery.acceptJoinRequest(entry, routing.response().getChannelContext().channel());
						HttpUtil.endResponse(routing.response(), HttpResponseStatus.ACCEPTED, response);
					} catch (SSLPeerUnverifiedException rejected) {
						routing.response().getChannelContext().close();
					} catch (IllegalArgumentException invalid) {
						HttpUtil.endResponse(routing.response(), HttpResponseStatus.BAD_REQUEST,
								new JsonObject().put("status", "failed").put("cause", invalid.getMessage()));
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

						HttpServerResponse response = routing.response();
						if (!discovery.ownsJoin(token, response.getChannelContext().channel())) {
							writeJoinStatus(response, null, false);
							return;
						}
						if (context.tcpMemoryBudget().discoveryOverloaded()) {
							HttpUtil.endResponse(response, HttpResponseStatus.SERVICE_UNAVAILABLE,
									new JsonObject().put("status", "failed").put("cause", "OVERLOADED"));
							return;
						}
						Object requestedWait = body.getValue("waitMillis");
						long waitMillis = requestedWait instanceof Number delay ? delay.longValue() : 0;
						if (waitMillis > 0 && discovery.awaitJoinStatus(token, waitMillis, response)) return;
						writeJoinStatus(response, discovery.getJoinStatus(token), false);
					} catch (SSLPeerUnverifiedException rejected) {
						routing.response().getChannelContext().close();
					} catch (Exception e) {
						HttpUtil.endResponse(routing.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
								new JsonObject().put("status", "failed").put("cause", e.getMessage()));
					}
				});
	}

	static ChannelFuture writeJoinStatus(HttpServerResponse response, JsonObject status, boolean waited) {
		HttpResponseStatus code;
		if (status == null) {
			code = HttpResponseStatus.NOT_FOUND;
			status = new JsonObject().put("status", "failed").put("cause", "token not found");
		} else {
			if (waited) status.put("waited", true);
			String stage = status.getString("status");
			code = "pending".equalsIgnoreCase(stage) || "connecting".equalsIgnoreCase(stage)
					? HttpResponseStatus.ACCEPTED : HttpResponseStatus.OK;
		}

		Buffer body = status.toBuffer();
		try {
			response.putHeader(HttpHeaders.CONTENT_TYPE, HttpHeaderValues.APPLICATION_JSON);
			response.setStatus(code);
			response.write(body);
			return response.end();
		} finally {
			body.release();
			// An already closed channel rejects end() before taking ownership of the response.
			if (!response.closed() && !response.getChannelContext().channel().isOpen()) response.release();
		}
	}
}
