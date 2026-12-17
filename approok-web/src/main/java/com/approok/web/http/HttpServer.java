package com.approok.web.http;

import java.util.stream.Stream;
import com.approok.core.documentation.ChannelSources.Entry;
import java.net.URI;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.http.HttpServerDiagnostics.Kind;
import com.approok.core.socket.http.HttpServerDiagnostics.Listener;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.route.HttpRouter;
import com.approok.web.socket.WebSocketManager;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.handler.codec.http.cors.CorsConfig;

/**
 * Netty HTTP listener for AppRook routes. Create it with an application context, install a
 * router, and wait for the listen callback before accepting traffic as ready. Use
 * {@link #stopGracefully()} to observe shutdown completion.
 */
public class HttpServer extends AbstractServer<HttpMessageSocket<HttpRequest>> {

	private HttpRouter requestHandler;
	private URI baseURI;
	private final boolean rejectPipelinedRequests;
	private WebSocketManager webSocketManager;
	private Handler<Void> closeHandler;
    private java.util.function.Supplier<Future<Void>> beforeStop = Future::succeededFuture;
    private volatile Future<Void> stopping;
    private volatile io.netty.channel.Channel listener;
    private volatile Listener listenerObservation;

    /**
     * Checks whether a listener is bound and currently active.
     *
     * @return whether the listener is active
     */
    public boolean isListening() { return listener != null && listener.isActive(); }

    /** {@return whether the bound listener is active and no graceful stop is pending} */
    public boolean isAcceptingTraffic() { return isListening() && stopping == null; }

    /**
     * Registers the asynchronous preparation step that runs before the listener closes.
     *
     * @param handler supplies the outcome of preparation work, such as withdrawing routes
     * @return this server
     */
    public HttpServer beforeStop(java.util.function.Supplier<Future<Void>> handler) { beforeStop = handler; return this; }

    /**
     * Runs the registered preparation step and closes the listener after preparation succeeds.
     * Concurrent callers share the outstanding operation. A preparation failure leaves the listener
     * available and permits a retry.
     *
     * @return future for listener close or shutdown failure
     */
    public Future<Void> stopGracefully() {
        com.approok.core.async.Promise<Void> completion = com.approok.core.async.Promise.promise();
        synchronized (this) {
            if (stopping != null) return stopping;
            stopping = completion.future();
        }
        try {
            beforeStop.get().onComplete(result -> {
                if (result.failed()) {
                    synchronized (this) { stopping = null; }
                    completion.tryFail(result.cause());
                } else if (listener != null) {
                    Listener observation = listenerObservation;
                    if (observation != null) observation.stopping();
                    listener.close().addListener(closed -> {
                        HttpServer.super.stop();
                        if (closed.isSuccess()) completion.tryComplete(); else completion.tryFail(closed.cause());
                    });
                } else {
                    Listener observation = listenerObservation;
                    if (observation != null) observation.stopping();
                    HttpServer.super.stop();
                    completion.tryComplete();
                }
            });
        } catch (RuntimeException failure) { synchronized (this) { stopping = null; } completion.tryFail(failure); }
        return completion.future();
    }

    @Override public void stop() { stopGracefully().onFailure(failure -> getContext().logger().error(failure)); }

	/**
	 * Creates the listener from server options. WebSocket support creates a manager when enabled.
	 *
	 * @param context hosting runtime context
	 * @param tcpServerConfig settings for the HTTP endpoint
	 */
	public HttpServer(Context context, HttpServerConfig tcpServerConfig) {
		this(context, tcpServerConfig, false);
	}

	/**
	 * Creates a listener with optional protection against overlapping HTTP/1.x requests.
	 *
	 * @param context hosting runtime context
	 * @param tcpServerConfig settings for the HTTP endpoint
	 * @param rejectPipelinedRequests whether to close when a second request arrives before the final response
	 */
	public HttpServer(Context context, HttpServerConfig tcpServerConfig, boolean rejectPipelinedRequests) {
		super(context, tcpServerConfig);
		this.rejectPipelinedRequests = rejectPipelinedRequests;

		try {
			setBaseURI(new URI((getConfig().isSsl() ? "https://" : "http://") + getConfig().getHost() + ":"
					+ getConfig().getPort()));

			if (tcpServerConfig.isWebSocketEnabled()) {
				setWebSocketManager(new WebSocketManager(context));
			}

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	/**
	 * Creates a listener with default HTTP settings at the supplied address.
	 *
	 * @param context hosting runtime context
	 * @param host listener host
	 * @param port listener port
	 */
	public HttpServer(Context context, String host, int port) {
		super(context, new HttpServerConfig().setHost(host).setPort(port));
		rejectPipelinedRequests = false;
		try {
			setBaseURI(new URI((getConfig().isSsl() ? "https://" : "http://") + getConfig().getHost() + ":"
					+ getConfig().getPort()));

		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	boolean rejectsPipelinedRequests() {
		return rejectPipelinedRequests;
	}

	/**
	 * Binds the configured listener and initializes the HTTP pipeline. On bind failure the
	 * server shuts down its boss and worker event loops.
	 *
	 * @param handler receives the listening server or a bind failure
	 */
	@Override
	public void listen(Handler<AsyncResult<AbstractServer<HttpMessageSocket<HttpRequest>>>> handler) {
		HttpServerConfig config = getConfig();
		Kind kind = config instanceof HttpDiscoveryServerConfig ? Kind.CLUSTER_DISCOVERY : Kind.APPLICATION;
		Listener observation = getContext().httpServerDiagnostics().register(kind, config.isSsl(), config.getRootPath(),
				getAddress(), config.getHost(), config.getPort());
		listenerObservation = observation;
		CorsConfig cors;
		try {
			cors = config.getCorsConfig().toNettyCorsConfig();
		} catch (RuntimeException failure) {
			observation.failed();
			super.stop();
			handler.handle(Future.failedFuture(failure));
			return;
		}

		Future<Channel> bind;
		try {
			ServerBootstrap b = new ServerBootstrap();
			config.initSocketWorker(b, getAddress().isDomainSocket());
			b.group(mBossGroup, mWorkerGroup).channel(HttpServerSocketChannel.class)
					.childHandler(new HttpServerChannelInitializer(this, config, observation, cors));
			bind = doBind(b);
		} catch (RuntimeException | Error failure) {
			observation.failed();
			throw failure;
		}

		bind.onComplete(hndlrDoBind -> {
			if (hndlrDoBind.succeeded()) {
				observation.bound(hndlrDoBind.result());
                listener = hndlrDoBind.result();
				if (kind == Kind.APPLICATION) {
					Runnable unregister = getContext().channelSources().register(() -> {
						HttpRouter router = getRequestHandler();
						if (router == null) return Stream.empty();
						return router.documentedRoutes().stream().map(entry ->
								new Entry(
										config.isSsl() ? "https" : "http", Integer.toString(config.getPort()),
										entry.route().method() == null ? "*" : entry.route().method(),
										entry.route().path(), entry.document()));
					});
					listener.closeFuture().addListener(closed -> unregister.run());
				}
				hndlrDoBind.result().closeFuture().addListener(closed -> {
					if (closeHandler != null) closeHandler.handle(null);
				});
				if (hndlrDoBind.result().localAddress() instanceof java.net.InetSocketAddress bound) {
					getConfig().setPort(bound.getPort());
				}
				getContext().logger().info("HTTP Server Started -> " + this);
				handler.handle(Future.succeededFuture(this));

			} else {
				observation.failed();
				mBossGroup.shutdownGracefully();
				mWorkerGroup.shutdownGracefully();
				handler.handle(Future.failedFuture(hndlrDoBind.cause()));
			}
		});
	}

	/** {@return the request handler} */
	public HttpRouter getRequestHandler() {
		return requestHandler;
	}

	/**
	 * Sets a callback fired when the bound listener closes.
	 *
	 * @param handler receives {@code null} after close, or {@code null} to clear the callback
	 * @return this server
	 */
	public HttpServer onClose(Handler<Void> handler) { closeHandler = handler; return this; }

	/**
	 * Installs the router used to dispatch incoming requests.
	 *
	 * @param requestHandler router to install before listening
	 * @return this server
	 */
	public HttpServer requestHandler(HttpRouter requestHandler) {
		this.requestHandler = requestHandler;
		this.requestHandler.setHttpServer(this);
		return this;
	}

	@Override
	public HttpServerConfig getConfig() {
		return (HttpServerConfig) super.getConfig();
	}

	@Override
	public void setConfig(AbstractTCPServerConfig config) {
		super.setConfig(config);
	}

	/** {@return the base URI} */
	public URI getBaseURI() {
		return baseURI;
	}

	/**
	 * Sets the base URI.
	 *
	 * @param baseURI new base URI
	 */
	public void setBaseURI(URI baseURI) {
		this.baseURI = baseURI;
	}

	@Override
	public String getThreadFactoryPrefix() {
		return getConfig().isSsl() ? "https" : "http";
	}

	/** {@return the WebSocket manager} */
	public WebSocketManager getWebSocketManager() {
		return webSocketManager;
	}

	/**
	 * Sets the WebSocket manager.
	 *
	 * @param webSocketManager new WebSocket manager
	 */
	public void setWebSocketManager(WebSocketManager webSocketManager) {
		this.webSocketManager = webSocketManager;
	}


}
