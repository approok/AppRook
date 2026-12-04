package com.approok.web.http.route;

import java.util.Optional;

import com.approok.core.async.Handler;
import com.approok.core.documentation.ChannelDocument;
import com.approok.web.http.HttpRoutingContext;

/**
 * A path, optional authority requirement and request handler. Use a terminal route as
 * an HTTP destination or mark a prefix route as middleware.
 */
public interface HttpRoute {

	/**
	 * Creates a route from a path descriptor.
	 * @param path route matching settings
	 * @return new route
	 */
	public static HttpRoute route(HttpPath path) {
		HttpRouteImpl routeImpl = new HttpRouteImpl(path);
		return routeImpl;
	}

	/**
	 * Attaches the callback to invoke when this route is selected.
	 * @param handler route callback
	 */
	public void handler(Handler<HttpRoutingContext> handler);

	/**
	 * Attaches documentation using the same mutation lifecycle as the route handler.
	 *
	 * @param document the documentation attached to the route or handler
	 * @return this route
	 * @throws UnsupportedOperationException if this route implementation cannot store documentation
	 */
	default HttpRoute document(ChannelDocument document) { return document(document, false); }

	/**
	 * Attaches documentation and optionally makes it eligible for Gateway publication.
	 *
	 * @param document the documentation attached to the route or handler
	 * @param publishOnGateway whether to publish this documented route through the gateway
	 * @return this route
	 * @throws UnsupportedOperationException if this route implementation cannot store documentation
	 */
	default HttpRoute document(ChannelDocument document, boolean publishOnGateway) {
		throw new UnsupportedOperationException();
	}

	/** {@return the optional documentation attached to the route} */
	default Optional<ChannelDocument> document() { return Optional.empty(); }

	/** {@return the optional documentation selected for Gateway publication} */
	default Optional<ChannelDocument> gatewayDocument() { return Optional.empty(); }

    /**
     * {@return the completion of the latest mutation, including live gateway coordination when applicable}
     */
    default com.approok.core.async.Future<Void> whenApplied() { return com.approok.core.async.Future.succeededFuture(); }

	/** {@return the route callback, or null until installed} */
	public Handler<HttpRoutingContext> handler();

	/** {@return the path} */
	public HttpPath getPath();

	/** {@return the authorities result} */
	public String authorities();

	/**
	 * Sets the authorities.
	 *
	 * @param authorities new authorities
	 * @return this HTTP route
	 */
	public HttpRoute setAuthorities(String authorities);

	/**
	 * Marks a prefix handler as middleware. Middleware participates in local dispatch.
	 * @return this route
	 * @throws UnsupportedOperationException if middleware is not supported
	 */
	default HttpRoute middleware() { throw new UnsupportedOperationException(); }
	/** {@return true when the route is middleware} */
	default boolean isMiddleware() { return false; }
}
