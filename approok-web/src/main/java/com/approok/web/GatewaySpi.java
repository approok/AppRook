 package com.approok.web;

import java.util.List;
import java.util.Map.Entry;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpServerResponse;

import io.netty.channel.Channel;

/**
 * Customizes how an application handles requests passing through an HTTP gateway. Implement the
 * hooks you need, and complete any decision callback so the gateway can continue or reject
 * forwarding.
 */
public interface GatewaySpi {

	/**
	 * Observes a forwarded request.
	 * @param fwId forwarding attempt identifier
	 * @param request original request
	 * @param ctx inbound channel
	 * @param info forwarding details
	 */
	public void forwarded(String fwId, HttpRequest request, Channel ctx, JsonObject info);

	/**
	 * To handle Candidate Nodes found for the request
	 *
	 * @param fwId fw ID for this operation
	 * @param request request for this operation
	 * @param nodes nodes for this operation
	 * @param handler - to select target node if send null the gateway selects one
	 * @param ctx context for this operation
	 */
	public void candidateNodesFound(String fwId, HttpRequest request, Channel ctx,
			List<Entry<String, ClusterNode>> nodes, Handler<AsyncResult<ClusterNode>> handler);

	/**
	 * To handle, no candidate node was found
	 * <p>
	 * If the channel close in this method, the handler must be set to false
	 *
	 * @param fwId fw ID for this operation
	 * @param request request for this operation
	 * @param handler callback that receives the boolean result or a reported failure
	 * @param ctx context for this operation
	 */
	public default void noCandidateNodeFound(String fwId, HttpRequest request, Channel ctx,
			Handler<AsyncResult<Boolean>> handler) {
		handler.handle(Future.succeededFuture(true));
	}

	/**
	 * To detect target node selected *
	 * <p>
	 * If the channel close in this method, the handler must be set to false
	 *
	 * @param fwId fw ID for this operation
	 * @param request request for this operation
	 * @param node cluster node targeted by this operation
	 * @param handler - if send false the forwarding operation is canceled
	 * @param ctx context for this operation
	 */
	public default void targetNodeSelected(String fwId, HttpRequest request, Channel ctx, ClusterNode node,
			Handler<AsyncResult<Boolean>> handler) {
		handler.handle(Future.succeededFuture(true));
	}

	/**
	 * To detect the response of the selected target for the request
	 * <p>
	 * If the channel close in this method, the handler must be set to false
	 *
	 * @param fwId fw ID for this operation
	 * @param request request for this operation
	 * @param targetResponse target response for this operation
	 * @param handler        - if send false the forwarding operation is canceled
	 * @param ctx context for this operation
	 */
	public default void responseReceived(String fwId, HttpRequest request, Channel ctx,
			HttpServerResponse targetResponse, Handler<AsyncResult<Boolean>> handler) {
		handler.handle(Future.succeededFuture(true));
	}

	/**
	 * Observes an error during the forwarding attempt.
	 * @param fwId forwarding attempt identifier
	 * @param request original request
	 * @param ctx inbound channel
	 * @param nodes candidate upstream nodes
	 * @param selectedNode selected upstream, when available
	 * @param cause forwarding failure
	 */
	public void caughtException(String fwId, HttpRequest request, Channel ctx,
			List<Entry<String, ClusterNode>> nodes, ClusterNode selectedNode, 
			Throwable cause);

}
