package com.approok.web.http;

import static io.netty.handler.codec.http.HttpHeaderNames.CONNECTION;
import static io.netty.handler.codec.http.HttpHeaderValues.CLOSE;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.approok.core.buffer.Buffer;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractMessage;
import com.approok.core.telemetry.TraceContext;
import com.approok.web.http.route.HttpRoute;
import com.approok.web.http.route.HttpRouter;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.util.AsciiString;

/**
 * Per-request routing state shared by a handler stack. Read the request and write to
 * its response. Middleware calls {@link #next()} to pass control to the next handler.
 */
public class HttpRoutingContext extends AbstractMessage {

	private static final long serialVersionUID = -7037785498391770052L;

	/** HTTP server request. */
	private final HttpRequest httpServerRequest;
	/** HTTP server response. */
	private final HttpServerResponse httpServerResponse;
	/** Router. */
	protected final HttpRouter mRouter;

	/** Routes. */
	private final List<HttpRoute> routes;
	/** Route. */
	private HttpRoute route;
	/** Cur route. */
	protected HttpRoute curRoute;
	/** Order. */
	protected int mOrder;

	/** Uploaded files. */
	private JsonArray uploadedFiles;
	/** Data. */
	private final Map<String, Object> data;

	/**
	 * Creates a HTTP routing context using the supplied settings.
	 *
	 * @param httpRouter HTTP router for this operation
	 * @param request request for this operation
	 * @param routes routes for this operation
	 * @param route route for this operation
	 * @param order order for this operation
	 */
	public HttpRoutingContext(HttpRouter httpRouter, HttpRequest request, List<HttpRoute> routes, HttpRoute route,
			int order) {
		super(Buffer.buffer());
		this.httpServerRequest = request;
		this.mOrder = order;
		this.mRouter = httpRouter;
		this.routes = routes;
		this.route = route;
		this.curRoute = route;
		this.data = new HashMap<>();
		this.httpServerResponse = initResponse(request);
	}

	/**
	 * Creates a HTTP routing context with the supplied request.
	 *
	 * @param request request for this operation
	 */
	public HttpRoutingContext(HttpRequest request) {
		super(Buffer.buffer());
		this.httpServerRequest = request;
		this.mOrder = 0;
		this.mRouter = null;
		this.routes = null;
		this.route = null;
		this.data = null;
		this.httpServerResponse = initResponse(request);
	}

	/**
	 * Initializes the response for this HTTP routing context.
	 *
	 * @param request request for this operation
	 * @return the init response result
	 */
	public HttpServerResponse initResponse(HttpRequest request) {

		AsciiString connectionValue = isKeepAlive() ? connectionValue = HttpHeaderValues.KEEP_ALIVE: CLOSE;

		HttpServerResponse response = new HttpServerResponse(request.getSocket(), request.protocolVersion(),
				HttpResponseStatus.OK, connectionValue == HttpHeaderValues.KEEP_ALIVE);
		response.headers().set(CONNECTION, connectionValue);

		return response;
	}

	/** {@return the body buffer exposed by the request} */
	public Buffer getBody() {
		return httpServerRequest.getBody();
	}

	/** {@return the request body interpreted as an AppRook JSON object} */
	public JsonObject getBodyAsJsonObject() {

		return httpServerRequest.getBody().toJsonObject();
	}

	/** {@return the request body's text representation} */
	public String getBodyAsString() {
		return httpServerRequest.getBody().toString();
	}

	/** {@return the request body as form data} */
	public Map<String, Buffer> getRequestBodyAsFormData() {
		return httpServerRequest.getFormData();
	}

	/** Invokes the next matching handler. If the route stack is exhausted, ends the response. */
	public void next() {
		
		int nextIndex = curRoute == null ? 0 : routes.indexOf(curRoute) + 1;
		HttpRoute opNextRoute = nextIndex < routes.size() ? routes.get(nextIndex) : null;
		curRoute=opNextRoute;
		if (opNextRoute==null) {
			response().end();
		} else {
			route = opNextRoute;
			if (!request().method().equals(HttpMethod.OPTIONS) && route.getPath().getMethod() != null
					&& !request().method().equals(route.getPath().getMethod())) {
				com.approok.web.HttpUtil.endResponse(response(), HttpResponseStatus.METHOD_NOT_ALLOWED);
				return;
			}
			invoke(route.handler());
		}
	}

	/**
	 * Invokes a route handler with this request's trace context, including after an async
	 * authorization.
	 *
	 * @param handler the callback to invoke for this operation
	 */
	public void invoke(Handler<HttpRoutingContext> handler) {
		try (var scope = TraceContext.enter(request().getServerTraceparent())) {
			handler.handle(this);
		}
	}

	/**
	 * Get the next {@link HttpRoute}
	 *
	 * @return the next route result
	 */
	public HttpRoute nextRoute() {
		Optional<HttpRoute> opNextRoute = routes.stream().filter(p -> p.getPath().getOrder() > mOrder).findFirst();
		return opNextRoute.isEmpty() ? null : opNextRoute.get();
	}

	/**
	 * Get the request params
	 *
	 * @return the parameters supplied by the caller
	 */
	public Map<String, String> params() {
		return httpServerRequest.params();
	}

	/**
	 * Decodes and caches upload metadata stored in the request's {@code files} header. The default
	 * body handler also adds metadata to this header. Treat header values as untrusted input.
	 *
	 * @return decoded array, or {@code null} when the header is absent
	 * @throws com.approok.core.json.JsonDecodeException if the header cannot be decoded as an array
	 */
	public JsonArray getUploadedFiles() {
		if (this.uploadedFiles == null && httpServerRequest.headers().contains("files")) {
			this.uploadedFiles = new JsonArray(httpServerRequest.getHeader("files").toString());
		}
		return this.uploadedFiles;
	}

	/** {@return the incoming request for this handler context} */
	public HttpRequest request() {
		return httpServerRequest;
	}

	/** {@return the response associated with the current request} */
	public HttpServerResponse response() {
		return httpServerResponse;
	}

	/** {@return whether keep alive is set} */
	public boolean isKeepAlive() {
		return HttpUtil.isKeepAlive(httpServerRequest);
	}

	@Override
	public AbstractMessage copy() {
		return null;
	}

	/** {@return the routes} */
	public List<HttpRoute> getRoutes() {
		return routes;
	}

	/** {@return the route} */
	public HttpRoute getRoute() {
		return route;
	}

	/** {@return the mutable request-scoped data map shared along the route stack} */
	public Map<String, Object> data() {
		return data;
	}

}
