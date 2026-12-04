package com.approok.web.http;

import java.util.Set;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

import io.netty.channel.Channel;


/**
 * Selects an upstream endpoint for an inbound proxy request. Install it on the proxy server.
 * Complete the callback with a routing decision and leave writing the HTTP response to the proxy.
 */
public interface HttpProxyRequestHandler {

	/**
	 * Resolves the upstream endpoint for an inbound request.
	 *
	 * @param request request to route
	 * @param channel inbound client channel
	 * @param handler receives the chosen endpoint or a routing failure
	 */
	public void handler(HttpRequest request, Channel channel, Handler<AsyncResult<HttpEndpoint>> handler);

	/**
	 * Variant used by the re-route path: selects an upstream endpoint while
	 * excluding endpoints that refused a connection or failed the shared health gate.
	 *
	 * <p>The default implementation delegates to the plain {@link #handler} and
	 * then rejects the result if it falls in {@code excludedEndpoints}, signalling
	 * failure so the caller can give up immediately rather than attempt a connect
	 * it knows will fail.  Implementations that have direct access to the node
	 * list (e.g. {@link com.approok.web.app.GatewayApplication}) should override
	 * this to filter out excluded endpoints <em>before</em> selection so that
	 * healthy nodes are preferred.
	 *
	 * @param request           the inbound HTTP request
	 * @param channel           the inbound client channel
	 * @param excludedEndpoints endpoints that must not be selected
	 * @param handler           receives the chosen endpoint, or a failure if none available
	 */
	public default void handler(HttpRequest request, Channel channel,
			Set<HttpEndpoint> excludedEndpoints,
			Handler<AsyncResult<HttpEndpoint>> handler) {
		// Default: delegate to the plain handler and reject excluded results.
		this.handler(request, channel, lb -> {
			if (!lb.succeeded()) {
				handler.handle(lb);
				return;
			}
			if (excludedEndpoints != null && excludedEndpoints.contains(lb.result())) {
				handler.handle(Future.failedFuture(
						new HttpProxyRoutingException(io.netty.handler.codec.http.HttpResponseStatus.SERVICE_UNAVAILABLE)));
			} else {
				handler.handle(lb);
			}
		});
	}
}

