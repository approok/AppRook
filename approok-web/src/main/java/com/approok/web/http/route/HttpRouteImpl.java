package com.approok.web.http.route;

import java.util.Objects;
import java.util.Optional;

import com.approok.core.async.Handler;
import com.approok.core.documentation.ChannelDocument;
import com.approok.web.http.HttpRoutingContext;

/**
 * Mutable route implementation used by the HTTP router. A router can serialize route mutations.
 * Observe {@link #whenApplied()} before relying on a change performed through that router.
 */
public class HttpRouteImpl implements HttpRoute {

	private volatile HttpPath path;

	private volatile Handler<HttpRoutingContext> handler;
	private volatile Documentation documentation;
	/**
	 * Holds the channel description and gateway publication choice for one route.
	 */
	private record Documentation(ChannelDocument document, boolean publishOnGateway) {}
	private volatile boolean middleware;
    private final java.util.function.Function<Runnable, com.approok.core.async.Future<Void>> mutation;
    private volatile com.approok.core.async.Future<Void> applied = com.approok.core.async.Future.succeededFuture();
    private volatile com.approok.core.async.Future<Void> registered = com.approok.core.async.Future.succeededFuture();

	private String authorities = "*";

	/**
	 * Creates a route whose changes run inline.
	 *
	 * @param path initial route rule
	 */
	public HttpRouteImpl(HttpPath path) {
		this(path, () -> {});
	}

	/**
	 * Creates a route whose inline changes notify an observer.
	 *
	 * @param path initial route rule
	 * @param changed callback invoked after each tracked change
	 */
	public HttpRouteImpl(HttpPath path, Runnable changed) {
		this(path, action -> { action.run(); changed.run(); return com.approok.core.async.Future.succeededFuture(); });
	}

    HttpRouteImpl(HttpPath path, java.util.function.Function<Runnable, com.approok.core.async.Future<Void>> mutation) {
		this.path = path;
		this.mutation = mutation;
	}

    void change(Runnable action) {
        if (registered.isComplated() && registered.failed()) { applied = registered; return; }
        applied = mutation.apply(action);
    }
    void register(Runnable action) { registered = applied = mutation.apply(action); }
    @Override public com.approok.core.async.Future<Void> whenApplied() { return applied; }


	@Override
	public String toString() {
		return "[path="+path+", authorities="+authorities+"]";
	}
	
	@Override
	public HttpPath getPath() {
		return path;
	}

	/**
	 * Applies a new route rule through the configured mutation mechanism.
	 *
	 * @param path non-null replacement rule
	 */
	public void setPath(HttpPath path) {
        java.util.Objects.requireNonNull(path);
		change(() -> this.path = path);
	}

	@Override
	public Handler<HttpRoutingContext> handler() {
		return handler;
	}

	@Override
	public void handler(Handler<HttpRoutingContext> handler) {
		change(() -> this.handler = handler);
	}

	@Override
	public HttpRoute document(ChannelDocument document, boolean publishOnGateway) {
		var settings = new Documentation(Objects.requireNonNull(document, "document"), publishOnGateway);
		change(() -> documentation = settings);
		return this;
	}

	@Override
	public Optional<ChannelDocument> document() {
		return Optional.ofNullable(documentation).map(Documentation::document);
	}

	@Override
	public Optional<ChannelDocument> gatewayDocument() {
		return Optional.ofNullable(documentation).filter(Documentation::publishOnGateway).map(Documentation::document);
	}

	@Override
	public HttpRoute middleware() {
		change(() -> middleware = true);
		return this;
	}

	@Override
	public boolean isMiddleware() { return middleware; }

	@Override
	public String authorities() {
		return this.authorities;
	}

	@Override
	public HttpRoute setAuthorities(String authorities) {
		this.authorities = authorities;
		return this;
	}

}
