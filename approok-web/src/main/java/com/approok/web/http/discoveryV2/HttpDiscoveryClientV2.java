package com.approok.web.http.discoveryV2;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.DefaultHttpResponseBodyHandler;
import com.approok.web.http.HttpHeaderValues;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientHandlerAdapter;
import com.approok.web.http.client.HttpClientRequest;

import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.GenericFutureListener;
import io.netty.util.concurrent.GlobalEventExecutor;
import io.netty.util.concurrent.ScheduledFuture;

/**
 * V2 HTTP client for talking to the (single) HTTP discovery server.
 * 
 * For now this is mostly config + URL plumbing. We'll add endpoints
 * step-by-step.
 */
public class HttpDiscoveryClientV2 {

	private static final long JOIN_STATUS_TIMEOUT_MARGIN_MILLIS = 100;
	private static final int MAX_STATUS_REDIRECTS = 5;

	private final Context context;
	private final HttpDiscoveryV2 discovery;
	private URL discoveryURL;
	private HttpClientConfig httpClientConfig;
	private volatile io.netty.channel.EventLoopGroup clientGroup;
	private int statusOverloadRetries;

	void statusOverloadRetries(int retries) {
		if (retries < 0 || retries > 3) throw new IllegalArgumentException("Invalid join status retry limit");
		statusOverloadRetries = retries;
	}

	private static final class StatusOverloaded extends RuntimeException {
		private static final long serialVersionUID = 1L;
		StatusOverloaded() { super("OVERLOADED", null, false, false); }
	}

	static long overloadDelayMillis(long interval, int retry) {
		long lower = Math.min(Integer.MAX_VALUE, Math.max(1, interval)) << retry;
		return java.util.concurrent.ThreadLocalRandom.current().nextLong(lower, lower * 2);
	}

	/**
	 * Creates a HTTP discovery client v2 with the supplied hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public HttpDiscoveryClientV2(Context context) {
		this(context, null);
	}

	HttpDiscoveryClientV2(Context context, HttpDiscoveryV2 discovery) {
		this.context = context;
		this.discovery = discovery;
	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/** {@return the discovery URL} */
	public URL getDiscoveryURL() {
		return discoveryURL;
	}

	/**
	 * Sets the discovery URL.
	 *
	 * @param discoveryURL new discovery URL
	 */
	public void setDiscoveryURL(URL discoveryURL) {
		this.discoveryURL = discoveryURL;
	}

	/** {@return the HTTP client configuration} */
	public HttpClientConfig getHttpClientConfig() {
		return httpClientConfig;
	}

	/**
	 * Sets the HTTP client configuration.
	 *
	 * @param httpClientConfig new HTTP client configuration
	 */
	public void setHttpClientConfig(HttpClientConfig httpClientConfig) {
		this.httpClientConfig = httpClientConfig;
	}

	void useClientGroup(io.netty.channel.EventLoopGroup group) {
		clientGroup = group;
	}

	private HttpClient createClient() {
		var group = clientGroup;
		return group == null ? new DiscoveryClient(httpClientConfig)
				: new DiscoveryClient(httpClientConfig, group);
	}

	// All requests, including status polls and redirects, wait for a verified handshake.
	private class DiscoveryClient extends HttpClient {
		DiscoveryClient(HttpClientConfig config) {
			super(HttpDiscoveryClientV2.this.context, config);
		}

		DiscoveryClient(HttpClientConfig config, io.netty.channel.EventLoopGroup group) {
			super(HttpDiscoveryClientV2.this.context, config, group);
		}

		@Override
		public ChannelHandler getChannelInitializer(Promise<HttpMessageSocket<HttpServerResponse>> connected) {
			var http = super.getChannelInitializer(connected);
			int limit = DiscoveryBodyLimit.effective(getConfig().getMaxInboundFrameBytes(), 0);
			var budget = getContext().tcpMemoryBudget();
			return new ChannelInitializer<Channel>() {
				@Override protected void initChannel(Channel socket) {
					var pipeline = socket.pipeline();
					pipeline.addLast(http);
					// Bound both the wire body and the expanded body. Only the latter is accumulated.
					pipeline.addBefore("inflater", "discoveryWireLimit", new DiscoveryBodyLimit(limit, null));
					pipeline.addAfter("inflater", "discoveryBodyLimit", new DiscoveryBodyLimit(limit, budget));
				}
			};
		}

		@Override
		public Future<HttpMessageSocket<HttpServerResponse>> connect() {
			if (discovery == null) return super.connect();
			try {
				setRemoteAddress(discovery.checkDestination(getRemoteAddress(), getConfig()));
			} catch (RuntimeException rejected) {
				return Future.failedFuture(rejected);
			}
			var ready = Promise.<HttpMessageSocket<HttpServerResponse>>promise();
			super.connect().onComplete(result -> {
				if (result.failed()) {
					ready.tryFail(result.cause());
					return;
				}
				var socket = result.result();
				var tls = socket.pipeline().get(io.netty.handler.ssl.SslHandler.class);
				if (tls == null) verify(socket, ready);
				else tls.handshakeFuture().addListener(done -> {
					if (done.isSuccess()) verify(socket, ready);
					else {
						socket.close();
						ready.tryFail(done.cause());
					}
				});
			});
			return ready;
		}

		private void verify(HttpMessageSocket<HttpServerResponse> socket,
				Promise<HttpMessageSocket<HttpServerResponse>> ready) {
			try {
				discovery.checkConnection(socket);
				ready.tryComplete(socket);
			} catch (Exception rejected) {
				socket.close();
				ready.tryFail(rejected);
			}
		}
	}

	private String buildPath(String route) {
		String base = getDiscoveryURL() != null ? getDiscoveryURL().getPath() : null;
		if (base == null || base.isEmpty()) {
			base = "/";
		}
		// Ensure single slash between base and route
		boolean baseEndsWithSlash = base.endsWith("/");
		boolean routeStartsWithSlash = route.startsWith("/");
		if (baseEndsWithSlash && routeStartsWithSlash) {
			return base + route.substring(1);
		}
		if (!baseEndsWithSlash && !routeStartsWithSlash) {
			return base + "/" + route;
		}
		return base + route;
	}

	/**
	 * Sends the message discovery request through the configured transport.
	 *
	 * @param handler callback that receives the completion outcome
	 */
	public void sendDiscoveryRequest(Handler<AsyncResult<Void>> handler) {
		sendDiscoveryRequest(false, handler);
	}

	/**
	 * Discovery probe with optional reconnect hint.
	 *
	 * When reconnect=true, the server may apply lighter-weight behavior.
	 *
	 * @param reconnect whether reconnect is enabled
	 * @param handler callback that receives the completion outcome
	 */
	public void sendDiscoveryRequest(boolean reconnect, Handler<AsyncResult<Void>> handler) {
		final HttpClient httpClient;
		try {
			httpClient = createClient();

			HttpClientRequest discoveryRequest = httpClient.post(getDiscoveryURL().getPort(),
					getDiscoveryURL().getHost(), buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_REQUEST));

			discoveryRequest.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);

			JsonObject discoveryRequestBody = new JsonObject().put("clusterName", getContext().cluster().getName())
					.put("nodeId", getContext().id()).put("reconnect", reconnect);

			discoveryRequest.go(discoveryRequestBody).onComplete(c -> {
				try {
					if (c.succeeded()) {
						if (c.result().status().code() == HttpResponseStatus.OK.code()) {
							c.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
								@Override
								public void handle(Buffer event) {
									try {
										httpClient.close();
									} catch (Exception ignore) {
									}
									handler.handle(Future.succeededFuture());
								}
							});
						} else {
							try {
								httpClient.close();
							} catch (Exception ignore) {
							}
							handler.handle(Future.failedFuture(new Exception(c.result().toString())));
						}
					} else {
						try {
							httpClient.close();
						} catch (Exception ignore) {
						}
						handler.handle(Future.failedFuture(c.cause()));
					}
				} catch (Exception e) {
					try {
						httpClient.close();
					} catch (Exception ignore) {
					}
					handler.handle(Future.failedFuture(e));
				}
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	/**
	 * Starts join with 202+token semantics.
	 *
	 * @param joinRequest join request for this operation
	 * @param handler callback that receives the string result or a reported failure
	 */
	public void requestJoinToken(JsonArray joinRequest, Handler<AsyncResult<String>> handler) {
		final HttpClient httpClient;
		try {
			httpClient = createClient();
			HttpClientRequest req = httpClient.post(getDiscoveryURL().getPort(), getDiscoveryURL().getHost(),
					buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_JOIN_REQUEST));
			req.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);

			req.go(joinRequest).onComplete(ar -> {
				try {
					if (ar.succeeded()) {
						int code = ar.result().status().code();
						if (code == HttpResponseStatus.ACCEPTED.code() || code == HttpResponseStatus.OK.code()) {
							ar.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
								@Override
								public void handle(Buffer event) {
									try {
										JsonObject body = event != null ? event.toJsonObject() : new JsonObject();
										String token = body.getString("token");
										httpClient.close();
										if (token == null || token.isEmpty()) {
											handler.handle(Future.failedFuture(
													new IllegalStateException("No token in join response")));
										} else {
											handler.handle(Future.succeededFuture(token));
										}
									} catch (Exception e) {
										try {
											httpClient.close();
										} catch (Exception ignore) {
										}
										handler.handle(Future.failedFuture(e));
									}
								}
							});
						} else {
							httpClient.close();
							handler.handle(Future.failedFuture(new Exception(ar.result().toString())));
						}
					} else {
						try {
							httpClient.close();
						} catch (Exception ignore) {
						}
						handler.handle(Future.failedFuture(ar.cause()));
					}
				} catch (Exception e) {
					try {
						httpClient.close();
					} catch (Exception ignore) {
					}
					handler.handle(Future.failedFuture(e));
				}
			}).onFailure(e -> {
				try {
					httpClient.close();
				} catch (Exception ignore) {
				}
				handler.handle(Future.failedFuture(e));
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	/**
	 * Handles the supplied token for this HTTP discovery client v2.
	 *
	 * @param token token for this operation
	 * @param handler callback that receives the JSON object result or a reported failure
	 */
	public void requestJoinStatus(String token, Handler<AsyncResult<JsonObject>> handler) {
		requestJoinStatus(token, 0, handler);
	}

	private void requestJoinStatus(String token, long waitMillis, Handler<AsyncResult<JsonObject>> handler) {
		StatusClient client = null;
		try {
			var config = httpClientConfig;
			if (config != null && config.isSsl() && handler instanceof StatusCallback callback) {
				callback.prepareTls(config);
				return;
			}
			client = createStatusClient(config, handler);
			if (handler instanceof StatusCallback callback && !callback.attach(client)) {
				client.close();
				return;
			}
			client.requestStatus(token, waitMillis);
		} catch (RuntimeException failure) {
			if (client != null) client.finish(Future.failedFuture(failure));
			else handler.handle(Future.failedFuture(failure));
		}
	}

	private StatusClient createStatusClient(HttpClientConfig config, Handler<AsyncResult<JsonObject>> handler) {
		var settings = new HttpClientConfig(config);
		settings.setReconnectAttempts(0);
		return new StatusClient(settings, handler);
	}

	/**
	 * Polls joinStatus until it includes a result or the total join status deadline expires.
	 *
	 * @param token token for this operation
	 * @param intervalMs interval in milliseconds
	 * @param timeoutMs timeout in milliseconds
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void waitForJoinResult(String token, long intervalMs, long timeoutMs,
			Handler<AsyncResult<JsonArray>> handler) {
		waitForJoinResult(token, intervalMs, timeoutMs, 0, handler);
	}

	void waitForJoinResult(String token, long intervalMs, long timeoutMs, long supportedWaitMillis,
			Handler<AsyncResult<JsonArray>> handler) {
		var config = getHttpClientConfig();
		long maxWait = config == null || config.getResponseTimeout() <= JOIN_STATUS_TIMEOUT_MARGIN_MILLIS
				? 0 : Math.max(0, Math.min(Math.min(supportedWaitMillis, HttpDiscoveryV2.MAX_JOIN_STATUS_WAIT_MILLIS),
						config.getResponseTimeout() - JOIN_STATUS_TIMEOUT_MARGIN_MILLIS));
		var group = clientGroup;
		EventExecutor executor = context != null ? context.getContextEventLoopGroup().next()
				: group != null ? group.next() : GlobalEventExecutor.INSTANCE;
		new JoinStatusPoll(token, intervalMs, timeoutMs, maxWait, executor, handler).start();
	}

	private final class JoinStatusPoll {
		private final String token;
		private final long intervalMs;
		private final long deadline;
		private final long maxWait;
		private final EventExecutor executor;
		private final Handler<AsyncResult<JsonArray>> completion;
		private final AtomicBoolean done = new AtomicBoolean();
		private final GenericFutureListener<io.netty.util.concurrent.Future<Object>> terminated =
				ignored -> stopped();
		private ScheduledFuture<?> expiry;
		private ScheduledFuture<?> retry;
		private StatusCallback current;
		private final int maxRetries = statusOverloadRetries;
		private int overloads;

		JoinStatusPoll(String token, long intervalMs, long timeoutMs, long maxWait,
				EventExecutor executor, Handler<AsyncResult<JsonArray>> completion) {
			this.token = token;
			this.intervalMs = intervalMs;
			this.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
			this.maxWait = maxWait;
			this.executor = executor;
			this.completion = completion;
		}

		void start() {
			if (executor != GlobalEventExecutor.INSTANCE) {
				executor.terminationFuture().addListener(terminated);
			}
			try {
				executor.execute(() -> {
					if (done.get()) return;
					try {
						expiry = executor.schedule(this::timeout, Math.max(0, deadline - System.nanoTime()),
								TimeUnit.NANOSECONDS);
						expiry.addListener(timer -> {
							if (timer.isCancelled() && executor.isShuttingDown()) stopped();
						});
						poll();
					} catch (RejectedExecutionException rejected) {
						stopped();
					}
				});
			} catch (RejectedExecutionException rejected) {
				stopped();
			}
		}

		private void poll() {
			retry = null;
			if (done.get()) return;
			if (executor.isShuttingDown()) {
				stopped();
				return;
			}
			long started = System.nanoTime();
			long remaining = deadline - started;
			if (remaining <= 0) {
				timeout();
				return;
			}
			long wait = Math.min(maxWait,
					Math.max(0, TimeUnit.NANOSECONDS.toMillis(remaining) - JOIN_STATUS_TIMEOUT_MARGIN_MILLIS));
			var callback = new StatusCallback(this, wait, started);
			current = callback;
			try {
				if (wait > 0) requestJoinStatus(token, wait, callback);
				else requestJoinStatus(token, callback); // Retain the public override path.
			} catch (RuntimeException failure) {
				finish(Future.failedFuture(failure));
			}
		}

		private void connectPrepared(StatusCallback callback, StatusClient client) {
			if (done.get() || current != callback) return;
			if (executor.isShuttingDown()) {
				stopped();
				return;
			}
			if (deadline - System.nanoTime() <= 0) {
				timeout();
				return;
			}
			try {
				client.requestStatus(token, callback.waitMillis);
			} catch (RuntimeException failure) {
				client.finish(Future.failedFuture(failure));
			}
		}

		private void received(StatusCallback callback, AsyncResult<JsonObject> status) {
			if (done.get() || current != callback) return;
			if (executor.isShuttingDown()) {
				stopped();
				return;
			}
			current = null;
			callback.cancel();
			long now = System.nanoTime();
			long remaining = deadline - now;
			if (remaining <= 0) {
				timeout();
				return;
			}
			if (status.failed()) {
				// Only a read-only status lookup may be repeated. Never resubmit the join or an application message.
				if (status.cause() instanceof StatusOverloaded && overloads < maxRetries) {
					long delay = TimeUnit.MILLISECONDS.toNanos(overloadDelayMillis(intervalMs, overloads++));
					if (delay < remaining) {
						try {
							retry = executor.schedule(this::poll, delay, TimeUnit.NANOSECONDS);
						} catch (RejectedExecutionException rejected) {
							stopped();
						}
						return;
					}
				}
				finish(Future.failedFuture(status.cause()));
				return;
			}
			try {
				var members = status.result().getJsonArray("result");
				if (members != null) {
					finish(Future.succeededFuture(members));
					return;
				}
				boolean waited = callback.waitMillis > 0 && Boolean.TRUE.equals(status.result().getValue("waited"));
				long delay = intervalMs - (waited ? TimeUnit.NANOSECONDS.toMillis(now - callback.started) : 0);
				retry = executor.schedule(this::poll, Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(Math.max(1, delay))),
						TimeUnit.NANOSECONDS);
			} catch (RuntimeException failure) {
				finish(Future.failedFuture(failure));
			}
		}

		private void timeout() {
			if (executor.isShuttingDown()) stopped();
			else finish(Future.failedFuture("Join status timeout"));
		}

		private void stopped() {
			finish(Future.failedFuture("Discovery status event loop is shutting down"));
		}

		private void finish(AsyncResult<JsonArray> result) {
			if (!done.compareAndSet(false, true)) return;
			if (executor != GlobalEventExecutor.INSTANCE) {
				executor.terminationFuture().removeListener(terminated);
			}
			if (expiry != null) expiry.cancel(false);
			if (retry != null) retry.cancel(false);
			if (current != null) current.cancel();
			current = null;
			completion.handle(result);
		}
	}

	private final class StatusCallback implements Handler<AsyncResult<JsonObject>> {
		final JoinStatusPoll poll;
		final long waitMillis;
		final long started;
		private FutureTask<Void> preparation;
		private StatusClient transport;
		private boolean cancelled;

		StatusCallback(JoinStatusPoll poll, long waitMillis, long started) {
			this.poll = poll;
			this.waitMillis = waitMillis;
			this.started = started;
		}

		synchronized void prepareTls(HttpClientConfig config) {
			if (cancelled) return;
			preparation = new FutureTask<>(() -> {
				try {
					var client = createStatusClient(config, this);
					if (attach(client)) {
						poll.executor.execute(() -> poll.connectPrepared(this, client));
					} else {
						client.close();
					}
				} catch (RuntimeException failure) {
					handle(Future.failedFuture(failure));
				}
				return null;
			});
			// Loading key material may block. Keep it off the poll and network event loops.
			Thread.ofVirtual().name("discovery-status-tls").start(preparation);
		}

		synchronized boolean attach(StatusClient client) {
			if (cancelled) return false;
			preparation = null;
			transport = client;
			return true;
		}

		synchronized void cancel() {
			cancelled = true;
			if (preparation != null) preparation.cancel(true);
			preparation = null;
			if (transport != null) transport.close();
			transport = null;
		}

		@Override
		public void handle(AsyncResult<JsonObject> status) {
			try {
				poll.executor.execute(() -> poll.received(this, status));
			} catch (RejectedExecutionException stopped) {
				cancel();
			}
		}
	}

	/** One status exchange with ownership of its channel even before the connection completes. */
	private record StatusExchange(URI uri, byte[] body, int redirects) {}

	private final class StatusClient extends DiscoveryClient {
		private final Handler<AsyncResult<JsonObject>> completion;
		private final AtomicBoolean closed = new AtomicBoolean();
		private volatile Channel channel;
		private StatusExchange exchange;

		StatusClient(HttpClientConfig config, Handler<AsyncResult<JsonObject>> completion) {
			super(config, HttpDiscoveryClientV2.this.clientGroup);
			this.completion = completion;
		}

		@Override
		public ChannelHandler getChannelInitializer(Promise<HttpMessageSocket<HttpServerResponse>> connected) {
			var http = super.getChannelInitializer(connected);
			var request = exchange;
			return new ChannelInitializer<Channel>() {
				@Override protected void initChannel(Channel socket) {
					channel = socket;
					if (closed.get()) {
						socket.close();
						return;
					}
					socket.pipeline().addLast(http);
					socket.pipeline().addBefore(socket.pipeline().context(HttpClientHandlerAdapter.class).name(),
							"discoveryStatusResponse", new StatusResponseHandler(request));
				}
			};
		}

		void requestStatus(String token, long waitMillis) {
			var body = new JsonObject().put("token", token);
			if (waitMillis > 0) body.put("waitMillis", waitMillis);
			var uri = URI.create(getDiscoveryURL().toString())
					.resolve(buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_JOIN_STATUS));
			send(new StatusExchange(uri, body.toString().getBytes(StandardCharsets.UTF_8), 0));
		}

		private void send(StatusExchange statusRequest) {
			if (closed.get()) return;
			exchange = statusRequest;
			var uri = statusRequest.uri();
			int port = uri.getPort() >= 0 ? uri.getPort() : "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
			connect(uri.getHost(), port).onComplete(connection -> {
				if (connection.failed()) {
					finish(Future.failedFuture(connection.cause()));
					return;
				}
				var socket = connection.result();
				if (closed.get()) {
					socket.close();
					return;
				}
				String path = uri.getRawPath();
				if (path == null || path.isEmpty()) path = "/";
				if (uri.getRawQuery() != null) path += "?" + uri.getRawQuery();
				var request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST,
						path, Unpooled.wrappedBuffer(statusRequest.body()));
				request.headers().set(HttpHeaderNames.HOST, uri.getHost());
				request.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
				request.headers().set(HttpHeaderNames.CONTENT_TYPE, "application/json");
				request.headers().set(HttpHeaderNames.USER_AGENT, HttpClient.DEFAULT_HEADER_USER_AGENT);
				request.headers().set(HttpHeaderNames.ACCEPT, HttpClient.DEFAULT_HEADER_ACCEPT);
				request.headers().set(HttpHeaderNames.ACCEPT_ENCODING, HttpClient.DEFAULT_HEADER_ACCEPT_ENCODING);
				HttpUtil.setContentLength(request, request.content().readableBytes());

				int responseTimeout = getConfig().getResponseTimeout();
				if (responseTimeout > 0) {
					var timeout = socket.eventLoop().schedule(
							() -> finish(Future.failedFuture("Discovery status response timed out")),
							responseTimeout, TimeUnit.MILLISECONDS);
					socket.closeFuture().addListener(ignored -> timeout.cancel(false));
					var responseHandler = socket.pipeline().get(StatusResponseHandler.class);
					responseHandler.headerTimeout = timeout;
				}
				socket.writeAndFlush(request).addListener(written -> {
					if (!written.isSuccess()) finish(Future.failedFuture(written.cause()));
				});
			});
		}

		@Override
		public void close() {
			if (closed.compareAndSet(false, true)) closeTransport();
		}

		private void closeTransport() {
			var socket = channel;
			if (socket != null && socket != getChannel()) socket.close();
			super.close();
		}

		void finish(AsyncResult<JsonObject> result) {
			if (!closed.compareAndSet(false, true)) return;
			closeTransport();
			completion.handle(result);
		}

		private final class StatusResponseHandler extends SimpleChannelInboundHandler<HttpObject> {
			private final StatusExchange request;
			private final ByteArrayOutputStream body = new ByteArrayOutputStream();
			private int status;
			private boolean redirecting;
			private ScheduledFuture<?> headerTimeout;

			StatusResponseHandler(StatusExchange request) {
				this.request = request;
			}

			@Override
			protected void channelRead0(ChannelHandlerContext ctx, HttpObject message) {
				if (redirecting) return;
				if (message instanceof HttpResponse response) {
					status = response.status().code();
					if (status >= 200 && headerTimeout != null) headerTimeout.cancel(false);
					if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
						redirect(ctx, response.headers().get(HttpHeaderNames.LOCATION));
						return;
					}
				}
				if (status < 200 || !(message instanceof HttpContent content)) return;
				var bytes = content.content();
				body.writeBytes(ByteBufUtil.getBytes(bytes, bytes.readerIndex(), bytes.readableBytes()));
				if (!(message instanceof LastHttpContent)) return;
				try {
					var result = body.size() == 0 ? new JsonObject() : new JsonObject(body.toString(StandardCharsets.UTF_8));
					if (status == 503 && "OVERLOADED".equals(result.getString("cause"))) {
						finish(Future.failedFuture(new StatusOverloaded()));
						return;
					}
					finish(status == 200 || status == 202 ? Future.succeededFuture(result)
							: Future.failedFuture(result.getString("cause", "Discovery join status returned HTTP " + status)));
				} catch (RuntimeException failure) {
					finish(Future.failedFuture(failure));
				}
			}

			private void redirect(ChannelHandlerContext ctx, String location) {
				try {
					if (location == null || request.redirects() >= MAX_STATUS_REDIRECTS) {
						throw new IllegalArgumentException("Invalid Discovery status redirect");
					}
					var uri = request.uri().resolve(location);
					if (!request.uri().getScheme().equalsIgnoreCase(uri.getScheme())
							|| uri.getHost() == null || uri.getUserInfo() != null) {
						throw new IllegalArgumentException("Invalid Discovery status redirect target");
					}
					redirecting = true;
					ctx.close().addListener(closedChannel -> {
						if (closedChannel.isSuccess()) send(new StatusExchange(uri, request.body(), request.redirects() + 1));
						else finish(Future.failedFuture(closedChannel.cause()));
					});
				} catch (RuntimeException failure) {
					finish(Future.failedFuture(failure));
				}
			}

			@Override
			public void channelInactive(ChannelHandlerContext ctx) throws Exception {
				if (!redirecting) finish(Future.failedFuture("Discovery status connection closed before the response completed"));
				super.channelInactive(ctx);
			}

			@Override
			public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
				finish(Future.failedFuture(cause));
			}
		}
	}


	// Legacy method kept for now (will be removed after migration)
	/**
	 * Sends the message join request through the configured transport.
	 *
	 * @param joinRequest join request for this operation
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void sendJoinRequest(JsonArray joinRequest, Handler<AsyncResult<JsonArray>> handler) {
		requestJoinToken(joinRequest, ar -> {
			if (ar.failed()) {
				handler.handle(Future.failedFuture(ar.cause()));
				return;
			}
			waitForJoinResult(ar.result(), 1000, 60000, handler);
		});
	}

	/**
	 * Sends the message node left through the configured transport.
	 *
	 * @param leftNodeId left node ID for this operation
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void sendNodeLeft(String leftNodeId, Handler<AsyncResult<JsonArray>> handler) {
		handler.handle(Future
				.failedFuture(new UnsupportedOperationException("HttpDiscoveryClientV2.sendNodeLeft not implemented")));
	}

	/**
	 * Sends the message heartbeat through the configured transport.
	 *
	 * @param heartbeat heartbeat for this operation
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void sendHeartbeat(JsonObject heartbeat, Handler<AsyncResult<JsonArray>> handler) {
		handler.handle(Future.failedFuture(
				new UnsupportedOperationException("HttpDiscoveryClientV2.sendHeartbeat not implemented")));
	}

	/**
	 * Sends the message get available communication port request through the configured transport.
	 *
	 * @param portRange port range for this operation
	 * @param handler callback that receives the buffer result or a reported failure
	 */
	public void sendGetAvailableCommPortRequest(String portRange, Handler<AsyncResult<Buffer>> handler) {
		handler.handle(Future.failedFuture(new UnsupportedOperationException(
				"HttpDiscoveryClientV2.sendGetAvailableCommPortRequest not implemented")));
	}

	/**
	 * Handles the supplied join request for this HTTP discovery client v2.
	 *
	 * @param joinRequest join request for this operation
	 * @param handler callback that receives the JSON object result or a reported failure
	 */
	public void requestJoin(JsonArray joinRequest, Handler<AsyncResult<JsonObject>> handler) {
		final HttpClient httpClient;
		try {
			httpClient = createClient();
			HttpClientRequest req = httpClient.post(getDiscoveryURL().getPort(), getDiscoveryURL().getHost(),
					buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_JOIN_REQUEST));
			req.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);

			req.go(joinRequest).onComplete(ar -> {
				try {
					if (ar.succeeded()) {
						int code = ar.result().status().code();
						if (code == HttpResponseStatus.ACCEPTED.code() || code == HttpResponseStatus.OK.code()) {
							ar.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
								@Override
								public void handle(Buffer event) {
									try {
										httpClient.close();
										JsonObject body = event != null ? event.toJsonObject() : new JsonObject();
										handler.handle(Future.succeededFuture(body));
									} catch (Exception e) {
										try {
											httpClient.close();
										} catch (Exception ignore) {
										}
										handler.handle(Future.failedFuture(e));
									}
								}
							});
						} else {
							httpClient.close();
							handler.handle(Future.failedFuture(new Exception(ar.result().toString())));
						}
					} else {
						try {
							httpClient.close();
						} catch (Exception ignore) {
						}
						handler.handle(Future.failedFuture(ar.cause()));
					}
				} catch (Exception e) {
					try {
						httpClient.close();
					} catch (Exception ignore) {
					}
					handler.handle(Future.failedFuture(e));
				}
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}
}
