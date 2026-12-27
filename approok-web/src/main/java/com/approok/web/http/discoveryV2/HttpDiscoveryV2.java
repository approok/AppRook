package com.approok.web.http.discoveryV2;

import java.net.URL;

import javax.net.ssl.SSLPeerUnverifiedException;
import java.util.UUID;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.Context;
import com.approok.core.Node;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Promise;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.AbstractDiscovery;
import com.approok.core.cluster.discovery.DefaultEventBusRegistryService;
import com.approok.core.cluster.discovery.Discovery.JoinSocketTracker;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.cluster.discovery.EventBusRegistryService;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import com.approok.core.utils.UtilNetwork;
import com.approok.core.utils.AppRookUUID;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpServer;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.route.HttpRouter;

import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpScheme;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;

/**
 * V2 rewrite of HTTP-based discovery.
 * 
 * Intentionally minimal scaffolding: we will add behavior step-by-step.
 */
public class HttpDiscoveryV2 extends AbstractDiscovery implements JoinSocketTracker {

	private final HttpDiscoveryClientV2 httpDiscoveryClient;
	private volatile boolean transportReady;
	private HttpClientConfig pendingSpiTls;
	private HttpServerConfig httpDiscoveryServerConfig;
	private boolean server;
	private URL discoveryURL;
	private volatile String localMemberUri;
	private volatile String coordinatorUri;
	private HttpDiscoveryMembers membership;
	private long generation = 1;
	private final Map<String, TCPMessageSocket> arriving = new HashMap<>();
	private final Set<String> announced = new HashSet<>();

	// Server-side scaffolding
	/** HTTP server. */
	protected HttpServer httpServer;
	/** HTTP router. */
	protected HttpRouter httpRouter;
	private volatile boolean activeServer;
	private volatile boolean stopped;
	private final DiscoveryChannelCatalog channelCatalog;

	private static final long QUEUE_WAIT_MILLIS = 120_000;
	static final String JOIN_STATUS_WAIT_MILLIS = "joinStatusWaitMillis";
	static final long MAX_JOIN_STATUS_WAIT_MILLIS = 2_000;
	private static final long MAX_JOIN_STATUS_RESOURCE_MILLIS = 2_250;
	private static final int MAX_HELD_JOIN_STATUSES = 32;
	private enum JoinStage { PENDING, CONNECTING, DONE }

	// Join state is accessed under this discovery instance's monitor.
	private final Map<String, JoinAttempt> joinsByToken;
	private final Map<String, JoinAttempt> joinsByNode;
	private final Deque<JoinAttempt> joinQueue;
	private final Set<JoinStatusWaiter> heldJoinStatuses = new HashSet<>();
	private JoinAttempt activeJoin;
	private final DefaultEventBusRegistryService evetBusRegistryService;

	private boolean recovering;
	private volatile boolean admitted;
	private Promise<Void> startup;
	private Future<Void> shutdown;

	private static final class JoinStatusChannel extends ChannelDuplexHandler {
		private int unfinished;
		private boolean finalResponse;
		private boolean held;
		private boolean closing;

		boolean canHold() {
			return unfinished == 1 && !held && !closing;
		}

		@Override
		public void channelRead(ChannelHandlerContext ctx, Object message) {
			if (message instanceof HttpRequest && !closing) {
				if (held) {
					closing = true;
					ctx.close();
				} else {
					unfinished++;
				}
			}
			if (closing) ReferenceCountUtil.release(message);
			else ctx.fireChannelRead(message);
		}

		@Override
		public void write(ChannelHandlerContext ctx, Object message, ChannelPromise promise) {
			if (message instanceof HttpResponse response) finalResponse = response.status().code() >= 200;
			if (finalResponse && message instanceof LastHttpContent) {
				finalResponse = false;
				promise = promise.unvoid();
				promise.addListener(written -> {
					if (written.isSuccess()) unfinished--;
					else ctx.close();
				});
			}
			ctx.write(message, promise);
		}
	}

	private static final class JoinStatusWaiter {
		final JoinAttempt attempt;
		final HttpServerResponse response;
		final Channel channel;
		final long deadline;
		ChannelFutureListener close;
		ScheduledFuture<?> timer;
		boolean dispatched;
		boolean submitted;

		JoinStatusWaiter(JoinAttempt attempt, HttpServerResponse response) {
			this.attempt = attempt;
			this.response = response;
			this.channel = response.getChannelContext().channel();
			this.deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(MAX_JOIN_STATUS_RESOURCE_MILLIS);
		}
	}


	// Both rounds must involve exactly the admissions and sockets that received the offer's preparation.
	private record JoinTarget(JoinAttempt admission, TCPMessageSocket socket) {}

	private static final class JoinAttempt {
		final String memberUri;
		long generation;
		int meshSize;
		List<JoinTarget> targets = List.of();
		final Map<String, String> awaiting = new HashMap<>();
		AbstractInteractMessage finalReport;
		final String token;
		final ClusterNode candidate;
		final boolean reconnect;
		final Set<TCPMessageSocket> pendingSockets = new HashSet<>();
		JoinStage stage = JoinStage.PENDING;
		ClusterNode member;
		boolean provisional;
		JsonObject progress;
		ScheduledFuture<?> expiry;
		JoinStatusWaiter statusWaiter;
		long joinTimeoutMillis;
		long deadlineNanos;

		JoinAttempt(ClusterNode candidate, boolean reconnect, String memberUri) {
			this.memberUri = memberUri;
			this.token = (reconnect ? "reconnect-" : "") + AppRookUUID.timeBasedUUID();
			this.candidate = candidate;
			this.reconnect = reconnect;
		}
	}

	/**
	 * Creates a HTTP discovery v2 with the supplied hosting AppRook context and configuration.
	 *
	 * @param context hosting AppRook context
	 * @param config settings to use
	 */
	public HttpDiscoveryV2(Context context, DiscoveryConfig config) {
		super(context, config, false);
		this.httpDiscoveryClient = new HttpDiscoveryClientV2(context, this);
		this.channelCatalog = new DiscoveryChannelCatalog(context);
		this.evetBusRegistryService = new DefaultEventBusRegistryService(context);
		// Preserve the initialization hook's position between the delegates and the join state.
		init();
		this.joinsByToken = new HashMap<>();
		this.joinsByNode = new HashMap<>();
		this.joinQueue = new ArrayDeque<>();
	}

	@Override
	public void init() {
		try {
			// 1) Determine if this node can act as HTTP discovery server (config present)
			httpDiscoveryServerConfig = (HttpServerConfig) getConfig().getHttpDiscoveryServerConfig();
			server = httpDiscoveryServerConfig != null;

			// 2) If server-config exists, set discovery server address to our own host:port
			// with rootPath
			if (server) {
				String scheme = (httpDiscoveryServerConfig.isSsl()
						|| cluster().getClusterConfig().getSslConfiguration().isSsl())
						? HttpScheme.HTTPS.toString()
						: HttpScheme.HTTP.toString();
				String rootPath = httpDiscoveryServerConfig.getRootPath();
				if (rootPath == null || rootPath.isEmpty()) {
					rootPath = "/";
				}
				// ensure single leading slash
				if (!rootPath.startsWith("/")) {
					rootPath = "/" + rootPath;
				}
				URL url = new URL(scheme, httpDiscoveryServerConfig.getHost(), httpDiscoveryServerConfig.getPort(), rootPath);
				getConfig().setDiscoveryServerAddress(url.toString());
			}

			initHttpDiscoveryClientConfig();
		} catch (Exception e) {
			getContext().logger().error(e);
		}
	}

	private void initHttpDiscoveryClientConfig() throws Exception {
		URL url = new URL(getConfig().getDiscoveryServerAddress());
		this.discoveryURL = url;
		httpDiscoveryClient.setDiscoveryURL(url);

		NetworkClientConfig provided = getConfig().getHttpDiscoveryClientConfig();
		HttpClientConfig clientConfig = (provided != null) ? new HttpClientConfig(provided)
				: new HttpClientConfig(getConfig());
		clientConfig.setMaxInboundFrameBytes(DiscoveryBodyLimit.effective(getConfig().getMaxInboundFrameBytes(),
				clientConfig.getMaxInboundFrameBytes()));

		HttpScheme httpScheme = "https".equalsIgnoreCase(url.getProtocol()) ? HttpScheme.HTTPS : HttpScheme.HTTP;
		if (provided == null) {
			clientConfig.setSsl(httpScheme == HttpScheme.HTTPS);
		}

		if (clientConfig.getConnectTimeout() <= 0) {
			clientConfig.setConnectTimeout(5 * 1000);
		}
		if (clientConfig.getSslHandshakeTimeout() <= 0) {
			clientConfig.setSslHandshakeTimeout(5);
		}

		// The JSON launcher selects the SPI client before WiApplication populates its TLS stores.
		// Track only that empty snapshot. A separately supplied HTTP client owns its settings.
		pendingSpiTls = provided != null && provided.getKeyStoreConfig() == null
				&& provided.getTrustStoreConfig() == null && provided == getConfig().getClientConfig()
				? clientConfig : null;
		httpDiscoveryClient.setHttpClientConfig(clientConfig);
		httpDiscoveryClient.statusOverloadRetries(getConfig().getJoinStatusOverloadRetries());
	}

	/** {@return the HTTP discovery client} */
	public HttpDiscoveryClientV2 getHttpDiscoveryClient() {
		return httpDiscoveryClient;
	}

	/** {@return whether server is set} */
	public boolean isServer() {
		return server;
	}

	@Override
	public boolean isActiveServer() {
		return activeServer;
	}

	/** {@return the HTTP discovery server configuration} */
	public HttpServerConfig getHttpDiscoveryServerConfig() {
		return httpDiscoveryServerConfig;
	}

	/** {@return the discovery URL} */
	public URL getDiscoveryURL() {
		return discoveryURL;
	}

	/** {@return the HTTP server} */
	public HttpServer getHttpServer() {
		return httpServer;
	}

	/** {@return the HTTP router} */
	public HttpRouter getHttpRouter() {
		return httpRouter;
	}

	@Override
	public synchronized void start(Handler<AsyncResult<Void>> handler) {
		if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
		if (startup != null) {
			startup.onComplete(handler);
			return;
		}
		var started = Promise.<Void>promise();
		startup = started;
		started.onComplete(result -> {
			synchronized (this) { startup = null; }
			handler.handle(result);
		});
		try {
			startHttpDiscovery(result -> {
				if (result.succeeded()) started.tryComplete();
				else started.tryFail(result.cause());
			});
		} catch (RuntimeException failure) {
			started.tryFail(failure);
		}
	}

	private void startHttpDiscovery(Handler<AsyncResult<Void>> handler) {
		if (!transportReady) throw new IllegalStateException("HTTP Discovery transport has not been validated");
		httpDiscoveryClient.useClientGroup(discoveryClientGroup());
		channelCatalog.registerPublisher();
		if (isServer()) {
			// First, detect if there is another discovery server already active.
			try {
				httpDiscoveryClient.sendDiscoveryRequest(probe -> {
					if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
					if (probe.succeeded()) {
						getContext().logger().warn("Another HTTP discovery server detected; switching to client mode");
						activeServer = false;
						channelCatalog.stopServing();
						try {
							if (httpServer != null) {
								try {
									httpServer.stop();
								} catch (Exception ignore) {
								}
								httpServer = null;
							}
							if (httpRouter != null) {
								httpRouter = null;
							}
							if (getContext().getAttributes() != null) {
								getContext().getAttributes().put("isHttpDiscoveryServer", false);
							}
							clearJoinState();
						} catch (Exception ignore) {
						}


						connectHttpDiscoveryServerV2(false, 0, handler);
					} else {
						// No other server reachable -> start local discovery server.
						try {
							httpServer = new HttpServer(getContext(), getHttpDiscoveryServerConfig());
							httpRouter = new HttpRouter((WiApplication) getContext());
							HttpDiscoveryControllersV2.register(getContext(), httpRouter, this);
							httpServer.requestHandler(httpRouter);
							prepareAndListen(httpServer, handler);
						} catch (Exception e) {
							activeServer = false;
							handler.handle(Future.failedFuture(e));
						}
					}
				});
			} catch (Exception e) {
				handler.handle(Future.failedFuture(e));
			}
			return;
		}

		// Client-only start path
		connectHttpDiscoveryServerV2(false, 0, handler);
	}

	private synchronized boolean activate(boolean docsReady) {
		if (stopped) return false;
		activeServer = true;
		getContext().getAttributes().put("isHttpDiscoveryServer", true);
		if (docsReady) channelCatalog.startServing();
		return true;
	}

	private void prepareAndListen(HttpServer server, Handler<AsyncResult<Void>> handler) {
		var config = getConfig().getDocumentation();
		if (config == null || !config.enabled()) {
			listen(server, null, handler);
			return;
		}
		channelCatalog.submit(() -> {
			try { return new DiscoveryDocs((WiApplication)getContext(), httpDiscoveryServerConfig, channelCatalog, config); }
			catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
		}).whenCompleteAsync((docs, failure) -> {
			if (failure != null) getContext().logger().warn("Discovery documentation disabled: " + failure.getMessage());
			listen(server, docs, handler);
		}, getContext().getContextEventLoopGroup().next());
	}

	/** No decrypted bytes may reach the HTTP decoder during member authentication. */
	private static final class PendingDiscoveryPeer extends ChannelInboundHandlerAdapter {
		@Override
		public void channelRead(ChannelHandlerContext ctx, Object message) {
			ReferenceCountUtil.release(message);
			ctx.close();
		}
	}

	private void installJoinHandlers(HttpServer server, io.netty.channel.ChannelPipeline pipeline) {
		pipeline.addAfter("responseEncoder", "discoveryJoinStatus", new JoinStatusChannel());
		int limit = DiscoveryBodyLimit.effective(getConfig().getMaxInboundFrameBytes(),
				server.getConfig().getMaxBodySize());
		pipeline.addAfter("responseEncoder", "discoveryBodyLimit",
				new DiscoveryBodyLimit(limit, getContext().tcpMemoryBudget()));
	}

	private void installJoinStatusChannels(HttpServer server) {
		var previous = server.getClientConnected();
		server.onClientConnected(socket -> {
			var pipeline = socket.pipeline();
			if (pipeline.get(JoinStatusChannel.class) != null) return;
			if (localMemberUri == null) {
				try {
					transportIdentity(socket);
				} catch (SSLPeerUnverifiedException rejected) {
					socket.close();
					return;
				}
				installJoinHandlers(server, pipeline);
				if (previous != null) previous.handle(socket);
				return;
			}

			// The HTTP server signals both channelActive and successful TLS negotiation.
			// Use one handshake listener per channel, even if the callbacks overlap.
			if (pipeline.get(PendingDiscoveryPeer.class) != null) return;
			var tls = pipeline.get(SslHandler.class);
			if (tls == null || !socket.isActive() || stopped) {
				socket.close();
				return;
			}
			var pending = new PendingDiscoveryPeer();
			pipeline.addAfter(pipeline.context(tls).name(), "pendingDiscoveryPeer", pending);
			tls.handshakeFuture().addListener(done -> {
				if (!done.isSuccess() || stopped || !socket.isActive() || pipeline.get(SslHandler.class) != tls) {
					socket.close();
					return;
				}
				try {
					if (peerUri(socket) == null) {
						socket.close();
						return;
					}
					installJoinHandlers(server, pipeline);
					if (previous != null) previous.handle(socket);
					if (socket.isActive() && !stopped) pipeline.remove(pending);
					else socket.close();
				} catch (SSLPeerUnverifiedException | RuntimeException rejected) {
					socket.close();
				}
			});
		});
	}


	private synchronized void listen(HttpServer server, DiscoveryDocs docs, Handler<AsyncResult<Void>> handler) {
		if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
		try {
			if (docs != null) docs.install(server);
			installJoinStatusChannels(server);
			server.listen(bound -> {
				if (bound.failed()) {
					activeServer = false;
					handler.handle(Future.failedFuture(bound.cause()));
				} else if (activate(docs != null)) {
					handler.handle(Future.succeededFuture());
				} else {
					bound.result().stop();
					handler.handle(Future.failedFuture("Discovery stopped"));
				}
			});
		} catch (RuntimeException failure) { handler.handle(Future.failedFuture(failure)); }
	}

	@Override
	public synchronized void stop(Handler<AsyncResult<Void>> handler) {
		if (shutdown == null) {
			var stoppedDiscovery = Promise.<Void>promise();
			shutdown = stoppedDiscovery.future();
			stopped = true;
			recovering = false;
			if (startup != null) startup.tryFail(new IllegalStateException("Discovery stopped"));
			activeServer = false;
			getContext().getAttributes().put("isHttpDiscoveryServer", false);
			channelCatalog.close();
			evetBusRegistryService.getConsumers().clear();
			// Cancelling join timeouts can enqueue work on the discovery client loop.
			clearJoinState();
			var clients = stopDiscoveryClients();
			var listener = Promise.<Void>promise();
			HttpServer owned = httpServer;
			if (owned == null) listener.tryComplete();
			else owned.stopGracefully().onComplete(closed -> {
				if (closed.failed()) listener.tryFail(closed.cause());
				else owned.getEventLoopGroup().terminationFuture().addListener(done -> {
					if (done.isSuccess()) listener.tryComplete();
					else listener.tryFail(done.cause());
				});
			});
			Futures.join(clients, listener.future()).onComplete(result -> {
				if (result.succeeded()) stoppedDiscovery.tryComplete();
				else stoppedDiscovery.tryFail(result.cause());
			});
		}
		shutdown.onComplete(handler);
	}

	private void connectHttpDiscoveryServerV2(boolean reconnect, int attempt, Handler<AsyncResult<Void>> handler) {
		coordinatorUri = null;
		connectHttpDiscoveryServerV2(reconnect, attempt, null, handler);
	}

	private void connectHttpDiscoveryServerV2(boolean reconnect, int attempt, HttpDiscoveryMesh.Offer retry,
			Handler<AsyncResult<Void>> handler) {
		if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
		var mesh = new HttpDiscoveryMesh(this, retry);
		Handler<AsyncResult<Void>> completed = result -> {
			if (result.succeeded()) handler.handle(result);
			else scheduleReconnect(reconnect, attempt, result.cause(), mesh.retryOffer(), handler);
		};
		try {
			httpDiscoveryClient.sendDiscoveryRequest(reconnect, probe -> {
				if (stopped) handler.handle(Future.failedFuture("Discovery stopped"));
				else if (probe.succeeded()) joinAndMesh(reconnect, mesh, completed);
				else completed.handle(probe);
			});
		} catch (Exception failure) {
			completed.handle(Future.failedFuture(failure));
		}
	}

	private void joinAndMesh(boolean reconnect, HttpDiscoveryMesh mesh, Handler<AsyncResult<Void>> handler) {
		try {
			JsonObject selfEntry = generateJoinEntry(getContext());
			if (reconnect) {
				selfEntry.put("reconnect", true);
			}
			JsonArray joinReq = new JsonArray().add(selfEntry);
			httpDiscoveryClient.requestJoin(joinReq, arResp -> {
				if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
				if (arResp.failed()) {
					handler.handle(Future.failedFuture(arResp.cause()));
					return;
				}

				JsonObject resp = arResp.result();
				String token = resp != null ? resp.getString("token") : null;
				if (token == null || token.isEmpty()) {
					handler.handle(Future.failedFuture("Join token missing"));
					return;
				}

				long supportedWait = joinStatusWaitMillis(resp);
				if (reconnect) {
					// Reconnect path: server returned the full member list (same as normal join).
					// Run the full mesh so this node re-establishes comm sockets to ALL cluster
					// members, not just discovery. The only difference from a normal join is that
					// we skip cache sync at the end — data is assumed to still be in sync.
					Handler<AsyncResult<Void>> reconnectMeshDone = arMesh -> {
						if (arMesh.succeeded()) {
							try {
								getContext().logger()
										.info("[HTTP-DISCOVERY-V2][RECONNECT][MESH_DONE] token=" + token + " nodeId="
												+ getContext().id() + " total="
												+ mesh.getLastTotal() + " success=" + mesh.getLastSuccess()
												+ " fail=" + mesh.getLastFail());
							} catch (Exception ignore) {
							}

							// After discovery restart, event-bus consumer registry on discovery is empty.
							// Re-register this node's local consumers directly on discovery.
							try {
								getContext().eventBus().reRegisterLocalConsumersOnDiscovery();
							} catch (Exception ignore) {
							}

							// No cache sync on reconnect.
							handler.handle(Future.succeededFuture());
						} else {
							handler.handle(Future.failedFuture(arMesh.cause()));
						}
					};

					JsonArray reconnectMembers = resp.getJsonArray("members");
					if (reconnectMembers != null && reconnectMembers.size() > 0) {
						mesh.build(token, reconnectMembers, reconnectMeshDone);
					} else {
						// No members yet — poll (same as normal join pending case)
						httpDiscoveryClient.waitForJoinResult(token, 1000, QUEUE_WAIT_MILLIS, supportedWait, arList -> {
							if (arList.failed()) {
								handler.handle(Future.failedFuture(arList.cause()));
								return;
							}
							mesh.build(token, arList.result(), reconnectMeshDone);
						});
					}
					return;
				}

				// --- Normal join path below ---
				Handler<AsyncResult<Void>> meshDoneHandler = arMesh -> {
					if (arMesh.succeeded()) {
						admitted = true;
						try {
							getContext().logger()
									.info("[HTTP-DISCOVERY-V2][MESH_DONE] token=" + token + " nodeId="
											+ getContext().id() + " total=" + mesh.getLastTotal()
											+ " success=" + mesh.getLastSuccess() + " fail=" + mesh.getLastFail());

							getContext().caching().synchronizeToCluster(hndlrSync -> {
								if (hndlrSync.succeeded()) {
									getContext().logger().info("Cache synchronization process successfully finished.");
								} else {
									getContext().logger().error("An error occurred on cache synchronization process -> "
											+ hndlrSync.cause().getMessage());
									hndlrSync.cause().printStackTrace();
								}
								handler.handle(Future.succeededFuture());
							});
						} catch (Exception e) {
							getContext().logger().error(e);
							handler.handle(Future.succeededFuture());
						}
					} else {
						handler.handle(Future.failedFuture(arMesh.cause()));
					}
				};

				JsonArray members = resp.getJsonArray("members");
				if (members != null && members.size() > 0) {
					mesh.build(token, members, meshDoneHandler);
					return;
				}

				httpDiscoveryClient.waitForJoinResult(token, 1000, QUEUE_WAIT_MILLIS, supportedWait, arList -> {
					if (arList.failed()) {
						handler.handle(Future.failedFuture(arList.cause()));
						return;
					}

					JsonArray nodesArr = arList.result();
					mesh.build(token, nodesArr, meshDoneHandler);
				});
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	private static long joinStatusWaitMillis(JsonObject offer) {
		return offer.getValue(JOIN_STATUS_WAIT_MILLIS) instanceof Number millis ? millis.longValue() : 0;
	}

	private void scheduleReconnect(boolean reconnect, int attempt, Throwable cause, HttpDiscoveryMesh.Offer retry,
			Handler<AsyncResult<Void>> handler) {
		int limit = reconnect ? getConfig().httpRecoveryAttempts() : getConfig().getReconnectAttempts();
		if (stopped || limit != -1 && attempt >= limit) {
			handler.handle(Future.failedFuture(cause));
			return;
		}
		long interval = getConfig().getReconnectInterval();
		if (interval <= 0) interval = 5000;
		getContext().logger().warn("HTTP Discovery retry in " + interval + " ms: " + cause);
		try {
			discoveryClientGroup().schedule(() -> connectHttpDiscoveryServerV2(reconnect, attempt + 1, retry, handler),
					interval, java.util.concurrent.TimeUnit.MILLISECONDS);
		} catch (IllegalStateException | java.util.concurrent.RejectedExecutionException shutdown) {
			handler.handle(Future.failedFuture(shutdown));
		}
	}

	private void tryActivateNextJoin() {
		if (stopped || !activeServer || activeJoin != null) return;
		JoinAttempt next;
		while ((next = joinQueue.pollFirst()) != null) {
			if (joinExpired(next)) {
				removeJoin(next);
				continue;
			}
			activeJoin = next;
			beginJoin(next);
			return;
		}
	}

	private void beginJoin(JoinAttempt attempt) {
		if (localMemberUri != null) {
			attempt.generation = ++generation;
			// The peer may open its direct sockets as soon as the HTTPS offer is returned.
			// Keep the offer pending until the existing members know whom to expect.
			attempt.targets = joinsByNode.values().stream().filter(prior -> prior.stage == JoinStage.DONE)
					.map(prior -> new JoinTarget(prior, prior.member.getComSocket())).toList();
			if (!attempt.targets.isEmpty()) {
				requestMemberUpdates(attempt);
				return;
			}
		}
		offerJoin(attempt);
	}

	private boolean currentConnection(JoinAttempt admission, TCPMessageSocket socket) {
		var peer = admission.member;
		return socket != null && socket.isActive() && peer.id().equals(socket.clusterPeerId())
				&& joinsByNode.get(peer.id()) == admission && cluster().getNodeById(peer.id()) == peer
				&& peer.getComSocket() == socket && cluster().getCommunicationSpi().getCommClients().get(peer.id()) == socket
				&& matchesJoin(admission, socket);
	}

	private void requestMemberUpdates(JoinAttempt attempt) {
		boolean preparing = attempt.stage == JoinStage.PENDING;
		try {
			var id = attempt.candidate.id();
			var notice = preparing
					? new HttpDiscoveryMembers.Member(id, attempt.memberUri, attempt.generation)
							.write(new JsonObject().put("id", id).put("memberUpdate", "prepare"))
					: generateJoinEntry(attempt.member).put("memberUpdate", "joined");
			for (var target : attempt.targets) attempt.awaiting.put(target.admission().member.id(), null);
			for (var target : attempt.targets) {
				if (activeJoin != attempt) return;
				if (joinExpired(attempt) || !currentConnection(target.admission(), target.socket())) {
					expireJoin(attempt);
					return;
				}
				var peer = target.admission().member;
				var message = new TCPMessage().setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST);
				// Use a different request ID per member and phase. Never disclose the joining member's token.
				attempt.awaiting.put(peer.id(), message.getId());
				var requestId = message.getId();
				int timeout = preparing ? cluster().getCommunicationSpi().getConfig().getMessageResponseTimeout()
						: Math.clamp(TimeUnit.NANOSECONDS.toMillis(attempt.deadlineNanos - System.nanoTime()) + 1,
								1, Integer.MAX_VALUE);
				sendIdentityUpdate(peer, notice, message, timeout, reply -> memberUpdated(attempt, target, requestId, reply));
			}
		} catch (Exception failure) {
			if (activeJoin == attempt) expireJoin(attempt);
		}
	}

	private synchronized void memberUpdated(JoinAttempt attempt, JoinTarget target, String requestId,
			AbstractInteractMessage reply) {
		var targetId = target.admission().member.id();
		if (stopped || activeJoin != attempt || !requestId.equals(attempt.awaiting.get(targetId))) return;
		boolean preparing = attempt.stage == JoinStage.PENDING;
		try {
			if (!reply.succeeded() || reply.getCode() != TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST_OK
					|| !requestId.equals(reply.getId()) || !targetId.equals(reply.getNodeId()) || joinExpired(attempt)
					|| reply.getSocket() != target.socket() || !currentConnection(target.admission(), target.socket())) {
				expireJoin(attempt);
				return;
			}
			var ack = readIdentityUpdate(reply);
			var version = ack.getValue("memberGeneration");
			if (!attempt.candidate.id().equals(ack.getValue("id"))
					|| !(version instanceof Long || version instanceof Integer)
					|| ((Number) version).longValue() != attempt.generation
					|| !preparing && !attempt.memberUri.equals(ack.getValue("memberUri"))
					|| !(preparing ? "prepared" : "applied").equals(ack.getValue("memberUpdate"))) {
				expireJoin(attempt);
				return;
			}
			attempt.awaiting.remove(targetId);
			if (!attempt.awaiting.isEmpty()) return;
			if (preparing) offerJoin(attempt);
			else completeJoin(attempt, attempt.finalReport);
		} catch (RuntimeException invalid) {
			if (activeJoin == attempt) expireJoin(attempt);
		}
	}

	private void offerJoin(JoinAttempt attempt) {
		if (localMemberUri != null) attempt.meshSize = cluster().getNodes().size();
		attempt.stage = JoinStage.CONNECTING;
		attempt.member = cluster().getNodes().compute(attempt.candidate.id(), (id, current) -> {
			if (current != null && current.getComSocket() != null && current.getComSocket().isActive()) return current;
			attempt.provisional = true;
			return attempt.candidate;
		});
		attempt.joinTimeoutMillis = httpDiscoveryServerConfig instanceof HttpDiscoveryServerConfig config
				? config.getJoinTimeoutMillis() : HttpDiscoveryServerConfig.DEFAULT_JOIN_TIMEOUT_MILLIS;
		armJoinTimeout(attempt, attempt.joinTimeoutMillis);
		wakeJoinStatus(attempt.statusWaiter);
	}

	private void armJoinTimeout(JoinAttempt attempt, long timeoutMillis) {
		cancelJoinTimeout(attempt);
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis);
		attempt.deadlineNanos = deadline;
		attempt.expiry = discoveryClientGroup().schedule(() -> {
			synchronized (this) {
				if (attempt.deadlineNanos == deadline && joinExpired(attempt)) expireJoin(attempt);
			}
		}, timeoutMillis, TimeUnit.MILLISECONDS);
	}

	private boolean joinExpired(JoinAttempt attempt) {
		return attempt.expiry != null && System.nanoTime() - attempt.deadlineNanos >= 0;
	}

	private void expireJoin(JoinAttempt attempt) {
		if (joinsByToken.get(attempt.token) != attempt) return;
		getContext().logger().warn("HTTP Discovery join timed out for node " + attempt.candidate.id());
		try {
			removeJoin(attempt);
			ClusterNode peer = attempt.member;
			if (!attempt.provisional || !cluster().getNodes().remove(peer.id(), peer)) return;
			var socket = peer.getComSocket();
			if (socket != null) {
				cluster().getCommunicationSpi().getCommClients().remove(peer.id(), socket);
				socket.close();
			}
			evetBusRegistryService.unregisterConsumer(peer.id());
			if (socket != null) cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, peer);
		} finally {
			tryActivateNextJoin();
		}
	}

	private void cancelJoinTimeout(JoinAttempt attempt) {
		if (attempt.expiry != null) attempt.expiry.cancel(false);
		attempt.expiry = null;
	}

	private void closePendingJoinSockets(JoinAttempt attempt) {
		var pending = List.copyOf(attempt.pendingSockets);
		attempt.pendingSockets.clear();
		pending.forEach(TCPMessageSocket::close);
	}

	private void clearMemberUpdates(JoinAttempt attempt) {
		for (var requestId : attempt.awaiting.values()) {
			if (requestId != null) cluster().getCommunicationSpi().cancelRequest(requestId);
		}
		attempt.awaiting.clear();
		attempt.targets = List.of();
		attempt.finalReport = null;
	}

	private void removeJoin(JoinAttempt attempt) {
		cancelJoinTimeout(attempt);
		var report = attempt.finalReport;
		clearMemberUpdates(attempt);
		joinsByToken.remove(attempt.token, attempt);
		joinsByNode.remove(attempt.candidate.id(), attempt);
		if (!stopped && activeServer && attempt.memberUri != null && attempt.generation > 0) {
			var departure = new HttpDiscoveryMembers.Member(attempt.candidate.id(), attempt.memberUri,
					attempt.generation).write(new JsonObject().put("id", attempt.candidate.id()));
			for (var other : List.copyOf(joinsByNode.values())) {
				if (other.stage == JoinStage.DONE) {
					sendIdentityUpdate(other.member, departure, new TCPMessage().setCode(TcpMessageCode.TCP_CLUSTER_NODE_LEFT),
							cluster().getCommunicationSpi().getConfig().getMessageResponseTimeout(), null);
				}
			}
		}
		wakeJoinStatus(attempt.statusWaiter);
		if (attempt.stage == JoinStage.PENDING) joinQueue.remove(attempt);
		if (activeJoin == attempt) activeJoin = null;
		closePendingJoinSockets(attempt);
		if (report != null && !report.isTerminated() && report.getSocket().isActive()) {
			try {
				replyToMeshStatus(report, null, "Discovery membership was not confirmed");
			} catch (RuntimeException disconnected) {
				report.getSocket().close();
			}
		}
		if (activeJoin != null && activeJoin.targets.stream().anyMatch(target -> target.admission() == attempt)) {
			expireJoin(activeJoin);
		}
	}

	private synchronized void clearJoinState() {
		clearMemberBindings();
		for (var attempt : joinsByToken.values()) {
			cancelJoinTimeout(attempt);
			clearMemberUpdates(attempt);
			closePendingJoinSockets(attempt);
		}
		for (var waiter : List.copyOf(heldJoinStatuses)) waiter.channel.close();
		joinsByToken.clear();
		joinsByNode.clear();
		joinQueue.clear();
		activeJoin = null;
	}

	private JoinAttempt currentJoin(String token) {
		JoinAttempt attempt = joinsByToken.get(token);
		if (attempt == null || !joinExpired(attempt)) return attempt;
		expireJoin(attempt);
		return null;
	}

	@Override
	public synchronized void joinCluster(ClusterNode node, boolean createCommSocket, Handler<AsyncResult<ClusterNode>> handler) {
		// V2 rule: no socket creation here; only register membership.
		// IMPORTANT: topologyChanged is deferred until mesh is complete.
		try {
			if (stopped || node == null || node.id() == null) {
				handler.handle(Future.failedFuture(new IllegalArgumentException("Invalid Discovery member or Discovery stopped")));
				return;
			}

			ClusterNode current = cluster().getNodes().compute(node.id(), (id, existing) ->
					existing != null && existing.getComSocket() != null && existing.getComSocket().isActive() ? existing : node);
			handler.handle(Future.succeededFuture(current));
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	@Override
	public void createComSocket(SocketAddress comAddress, Handler<AsyncResult<TCPMessageSocket>> handler) {
		openMeshSocket(comAddress, null, false, handler);
	}

	void connectMeshPeer(ClusterNode peer, boolean coordinator, Handler<AsyncResult<TCPMessageSocket>> handler) {
		if (localMemberUri == null) createComSocket(peer.getComAddress(), handler);
		else openMeshSocket(peer.getComAddress(), peer.id(), coordinator, handler);
	}

	private void openMeshSocket(SocketAddress comAddress, String peerId, boolean coordinator,
			Handler<AsyncResult<TCPMessageSocket>> handler) {
		var completion = Promise.<TCPMessageSocket>promise();
		completion.onComplete(handler);
		try {
			var settings = communicationClientSettings();
			discoveryTcpClient(comAddress, settings).connect().onComplete(connected -> {
				if (connected.failed()) {
					completion.tryFail(connected.cause());
					return;
				}
				TCPMessageSocket socket = connected.result();
				try {
					transportIdentity(socket);
					verifyMeshPeer(socket, peerId, coordinator);
					var timeout = socket.eventLoop().schedule(() -> completion.tryFail(
							new java.util.concurrent.TimeoutException("Discovery communication handshake timed out")),
							Math.max(1, settings.getSocketTimeout()), java.util.concurrent.TimeUnit.MILLISECONDS);
					completion.onComplete(result -> {
						timeout.cancel(false);
						if (result.failed()) socket.close();
					});
					socket.closeFuture().addListener(closed -> {
						completion.tryFail(new java.io.IOException("Discovery communication closed during handshake"));
						cluster().getCommunicationSpi().notifyClientClosed(socket);
					});
					socket.handler(message -> {
						if (message.getCode() == TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED_OK) {
							if (peerId != null && !peerId.equals(message.getNodeId())) {
								completion.tryFail(new SSLPeerUnverifiedException("Unexpected Discovery mesh member"));
							} else completion.tryComplete(socket);
						} else if (localMemberUri != null && !completion.isComplated()) {
							completion.tryFail(new SSLPeerUnverifiedException("Discovery mesh acknowledgement required"));
						} else {
							cluster().getCommunicationSpi().getMessageReceiveHandler().handle(message);
						}
					});
					TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED)
							.setNodeId(getContext().id()).setPayload(Buffer.buffer(""));
					socket.writeAndFlush(message.serialize().toComBuff()).addListener(written -> {
						if (!written.isSuccess()) completion.tryFail(written.cause());
					});
				} catch (Exception failure) {
					socket.close();
					completion.tryFail(failure);
				}
			});
		} catch (Exception failure) {
			completion.tryFail(failure);
		}
	}

	boolean hasMeshConnection(ClusterNode peer) {
		ClusterNode current = cluster().getNodeById(peer.id());
		if (localMemberUri != null && current != null && !activeServer) {
			try {
				verifyMeshPeer(current.getComSocket(), peer.id(), Boolean.TRUE.equals(peer.attribute("isHttpDiscoveryServer")));
			} catch (SSLPeerUnverifiedException rejected) {
				return false;
			}
		}
		return current != null && java.util.Objects.equals(current.getComAddress(), peer.getComAddress())
				&& current.getComSocket() != null && current.getComSocket().isActive()
				&& matchesCoordinator(peer, current.getComSocket());
	}

	private boolean matchesCoordinator(ClusterNode peer, Channel channel) {
		if (!Boolean.TRUE.equals(peer.attribute("isHttpDiscoveryServer"))) return true;
		try {
			return java.util.Objects.equals(coordinatorUri, peerUri(channel));
		} catch (SSLPeerUnverifiedException rejected) {
			return false;
		}
	}

	synchronized Future<Void> attachMeshConnection(ClusterNode peer, TCPMessageSocket connection) {
		try {
			if (localMemberUri != null) verifyMeshPeer(connection, peer.id(), Boolean.TRUE.equals(peer.attribute("isHttpDiscoveryServer")));
		} catch (SSLPeerUnverifiedException rejected) {
			connection.close();
			return Future.failedFuture(rejected);
		}
		if (stopped || !connection.isActive()) {
			connection.close();
			return Future.failedFuture("Discovery communication closed during join");
		}
		if (!matchesCoordinator(peer, connection)) {
			connection.close();
			return Future.failedFuture("HTTP Discovery and Node TCP coordinator identities differ");
		}
		if (hasMeshConnection(peer)) {
			connection.close();
			return Future.succeededFuture();
		}
		peer.setComSocket(connection);
		ClusterNode old = cluster().getNodes().put(peer.id(), peer);
		var oldConnection = cluster().getCommunicationSpi().getCommClients().put(peer.id(), connection);
		if (old != null && old.getComSocket() != null && old.getComSocket() != connection) old.getComSocket().close();
		if (oldConnection != null && oldConnection != connection) oldConnection.close();
		if (!connection.isActive()) {
			leaveNode(peer);
			return Future.failedFuture("Discovery communication closed during join");
		}
		cluster().getTopologyChangeHandler().topologyChanged(old == null ? TopologyChangeEventType.NODE_JOINED
				: TopologyChangeEventType.NODE_RECONNECTED, peer);
		return Future.succeededFuture();
	}

	@Override
	public synchronized boolean trackPendingJoinSocket(String nodeId, TCPMessageSocket socket) {
		if (!matchesPendingJoin(nodeId, socket)) return false;
		JoinAttempt attempt = joinsByNode.get(nodeId);
		attempt.pendingSockets.add(socket);
		socket.closeFuture().addListener(closed -> {
			synchronized (this) {
				attempt.pendingSockets.remove(socket);
			}
		});
		return true;
	}

	synchronized boolean matchesPendingJoin(String nodeId, Channel channel) {
		if (stopped || !activeServer || nodeId == null) return false;
		JoinAttempt attempt = joinsByNode.get(nodeId);
		return attempt != null && currentJoin(attempt.token) == attempt && attempt.stage == JoinStage.CONNECTING
				&& cluster().getNodeById(nodeId) == attempt.member && matchesJoin(attempt, channel);
	}

	@Override
	public synchronized void processMeshStatus(AbstractInteractMessage message) {
		if (stopped || !activeServer) return;
		try {
			JsonObject payload = message.deserializePayload();
			String nodeId = message.getNodeId();
			String token = payload.getString("token");
			JoinAttempt attempt = currentJoin(token);
			ClusterNode peer = attempt == null ? null : attempt.member;
			if (peer == null || !peer.id().equals(nodeId) || cluster().getNodeById(nodeId) != peer
					|| !(message.getSocket() instanceof TCPMessageSocket socket)
					|| !nodeId.equals(socket.clusterPeerId()) || !socket.isActive() || !matchesJoin(attempt, socket)) {
				replyToMeshStatus(message, null, "Discovery join is no longer active");
				return;
			}
			if (peer.getComSocket() != socket) {
				if (attempt.stage != JoinStage.CONNECTING || peer.getComSocket() != null
						|| !attempt.pendingSockets.remove(socket)) {
					replyToMeshStatus(message, null, "Discovery join cannot associate this communication socket");
					return;
				}
				var communication = cluster().getCommunicationSpi();
				peer.setComSocket(socket);
				communication.getCommClients().put(nodeId, socket);
				// Until admission, authenticated joiners retain the mesh-status-only handler.
				if (localMemberUri == null) socket.handler(communication.getMessageReceiveHandler()::handle);
			}
			if (attempt.stage == JoinStage.DONE) {
				replyToMeshStatus(message, meshAcknowledgement(token, nodeId, true), null);
				return;
			}
			if (attempt.finalReport != null) {
				if (!attempt.finalReport.getId().equals(message.getId())) {
					replyToMeshStatus(message, null, "Discovery membership confirmation is pending");
				}
				return;
			}

			Integer total = payload.getInteger("total");
			Integer success = payload.getInteger("success");
			Integer fail = payload.getInteger("fail");
			Boolean reportedDone = payload.getBoolean("done");
			boolean done = reportedDone != null ? reportedDone :
					total != null && success != null && fail != null && (long) success + fail >= total;
			if (localMemberUri != null && (fail == null || fail != 0 || total == null || total != attempt.meshSize
					|| cluster().getNodes().size() != attempt.meshSize + 1
					|| success == null || success < 1 || success > total || done && !total.equals(success))) {
				replyToMeshStatus(message, null, "Authenticated mesh is incomplete");
				expireJoin(attempt);
				return;
			}
			attempt.progress = new JsonObject().put("total", total).put("success", success).put("fail", fail)
					.put("lastTargetNodeId", payload.getString("lastTargetNodeId", payload.getString("current")))
					.put("lastStatus", payload.getString("lastStatus", payload.getString("status", "connecting")))
					.put("error", payload.getString("error")).put("done", false);
			if (!done) {
				replyToMeshStatus(message, meshAcknowledgement(token, nodeId, false), null);
				return;
			}

			if (!attempt.targets.isEmpty()) {
				// Stay provisional under the original deadline until every existing member has applied the update.
				attempt.finalReport = message;
				requestMemberUpdates(attempt);
				return;
			}
			completeJoin(attempt, message);
		} catch (Exception failure) {
			getContext().logger().error(failure);
			if (!message.isTerminated()) replyToMeshStatus(message, null, "Discovery could not process mesh status");
		}
	}

	private void completeJoin(JoinAttempt attempt, AbstractInteractMessage report) {
		var peer = attempt.member;
		if (localMemberUri != null) {
			var socket = peer.getComSocket();
			if (stopped || !activeServer || activeJoin != attempt || !attempt.awaiting.isEmpty()
					|| report.getSocket() != socket || !currentConnection(attempt, socket)
					|| attempt.meshSize != attempt.targets.size() + 1 || cluster().getNodes().size() != attempt.meshSize + 1
					|| attempt.targets.stream().anyMatch(target -> !currentConnection(target.admission(), target.socket()))
					|| joinExpired(attempt)) {
				expireJoin(attempt);
				return;
			}
			socket.handler(cluster().getCommunicationSpi().getMessageReceiveHandler()::handle);
		}
		clearMemberUpdates(attempt);
		attempt.stage = JoinStage.DONE;
		attempt.progress.put("done", true);
		cancelJoinTimeout(attempt);
		try {
			closePendingJoinSockets(attempt);
			replyToMeshStatus(report, meshAcknowledgement(attempt.token, peer.id(), true), null);
			cluster().getTopologyChangeHandler().topologyChanged(attempt.reconnect
					? TopologyChangeEventType.NODE_RECONNECTED : TopologyChangeEventType.NODE_JOINED, peer);
			if (localMemberUri == null) broadcastJoinToExistingNodes(peer.id());
		} finally {
			if (activeJoin == attempt) activeJoin = null;
			tryActivateNextJoin();
		}
	}

	private JsonObject meshAcknowledgement(String token, String nodeId, boolean done) {
		return new JsonObject().put("ok", true).put("token", token).put("nodeId", nodeId).put("done", done);
	}

	private void replyToMeshStatus(AbstractInteractMessage message, JsonObject acknowledgement, String failure) {
		message.setCode(TcpMessageCode.TCP_DISCOVERY_MESH_STATUS_ACK).setNodeId(getContext().id());
		if (failure != null) {
			message.replyFail(failure);
			return;
		}
		Buffer payload = acknowledgement.toBuffer();
		try {
			message.replySuccess(payload);
		} finally {
			payload.release();
		}
	}

	/**
	 * Handles the supplied joining node ID for this HTTP discovery v2.
	 *
	 * @param joiningNodeId joining node ID for this operation
	 */
	public synchronized void broadcastJoinToExistingNodes(String joiningNodeId) {
		if (localMemberUri != null) return;
		try {
			ClusterNode joiner = cluster().getNodes().get(joiningNodeId);
			if (joiner == null) {
				return;
			}

			// Skip broadcasting discovery-node itself; we only need existing non-discovery
			// peers
			for (ClusterNode target : cluster().getNodes().values()) {
				if (target == null || target.id() == null) {
					continue;
				}
				if (target.id().equals(getContext().id())) {
					continue;
				}
				if (target.id().equals(joiningNodeId)) {
					continue;
				}

				boolean isDiscovery = false;
				try {
					Object v = target.getAttributes() != null ? target.getAttributes().get("isHttpDiscoveryServer")
							: null;
					isDiscovery = v instanceof Boolean b && b;
				} catch (Exception ignore) {
				}
				if (isDiscovery) {
					continue;
				}

				if (isProvisional(target)) continue;

				try {
					
					if (target.getComSocket() == null && cluster().getCommunicationSpi().getCommClients().get(target.id()) == null) {
						continue;
						
					}
					
					broadcastJoinToTarget(joiningNodeId, joiner, target, 0);
				} catch (Exception e) {
					getContext().logger().warn("[HTTP-DISCOVERY-V2] join broadcast build/send failed for target="
							+ target.id() + " -> " + e.getMessage());
				}
			}
		} catch (Exception e) {
			getContext().logger().warn("[HTTP-DISCOVERY-V2] broadcastJoinToExistingNodes failed -> " + e.getMessage());
		}
	}

	private void broadcastJoinToTarget(String joiningNodeId, ClusterNode joiner, ClusterNode target, int attempt) {
		try {
			Buffer joinerDef;
			try {
				joinerDef = generateJoinEntry(joiner).toBuffer();
			} catch (Exception e) {
				getContext().logger()
						.warn("[HTTP-DISCOVERY-V2] join broadcast skipped (joinerDef build failed). joinerId="
								+ joiningNodeId + " -> " + e.getMessage());
				return;
			}

			TCPMessage msg = new TCPMessage().setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST).setNodeId(joiningNodeId)
					.setPayload(joinerDef);
			cluster().getCommunicationSpi().send(target, msg, ar -> {
				if (ar.failed()) {
					getContext().logger()
							.warn("[HTTP-DISCOVERY-V2] join broadcast to " + target.id() + " failed -> " + ar.cause());
				}
			});
		} catch (Exception e) {
			getContext().logger().warn("[HTTP-DISCOVERY-V2] join broadcast build/send failed for target="
					+ (target != null ? target.id() : "null") + " -> " + e.getMessage());
		}
	}

	private void sendIdentityUpdate(ClusterNode target, JsonObject update, TCPMessage message, int timeout,
			Handler<AbstractInteractMessage> callback) {
		var buffer = update.toBuffer();
		try {
			var socket = target.getComSocket();
			if (socket == null || !socket.isActive() || !matchesJoin(joinsByNode.get(target.id()), socket)) {
				if (callback != null) callback.handle(new TCPMessage(new SSLPeerUnverifiedException("Member unavailable")));
				if (socket != null) socket.close();
				return;
			}
			var communication = cluster().getCommunicationSpi();
			message.setPayload(buffer);
			var write = communication.send(target, message, timeout, callback);
			if (write == null) socket.close();
			else write.addListener(done -> { if (!done.isSuccess()) socket.close(); });
		} finally {
			buffer.release();
		}
	}

	static JsonObject readIdentityUpdate(AbstractInteractMessage message) {
		var payload = message.getPayload();
		if (payload == null) throw new IllegalArgumentException("Missing Discovery update");
		try {
			return payload.toJsonObject();
		} finally {
			payload.release();
		}
	}

	private void verifyUpdateSender(AbstractInteractMessage message) throws SSLPeerUnverifiedException {
		var id = message.getNodeId();
		var current = id == null ? null : cluster().getNodeById(id);
		if (stopped || activeServer || current == null || current.getComSocket() != message.getSocket()) {
			throw new SSLPeerUnverifiedException("Discovery update requires the current coordinator connection");
		}
		verifyMeshPeer(message.getSocket(), id, true);
	}

	@Override
	public synchronized boolean trackDirectJoinSocket(String nodeId, TCPMessageSocket socket) {
		if (localMemberUri == null || activeServer || stopped || !announced.contains(nodeId) || arriving.containsKey(nodeId)) {
			return false;
		}
		try {
			verifyMeshPeer(socket, nodeId, false);
		} catch (SSLPeerUnverifiedException rejected) {
			return false;
		}
		// Acknowledge only the transport. Do not dispatch application data before the coordinator commits.
		socket.config().setAutoRead(false);
		socket.observeClusterPeer(nodeId);
		if (!nodeId.equals(socket.clusterPeerId())) return false;
		socket.handler(message -> socket.close());
		arriving.put(nodeId, socket);
		socket.closeFuture().addListener(closed -> {
			synchronized (this) { arriving.remove(nodeId, socket); }
		});
		return true;
	}

	private void receiveMemberUpdate(AbstractInteractMessage message) throws Exception {
		verifyUpdateSender(message);
		var update = readIdentityUpdate(message);
		if ("prepare".equals(update.getString("memberUpdate"))) {
			var member = membership.prepare(update);
			announced.add(member.id());
			replyMemberUpdate(message, member, "prepared");
			return;
		}
		if (!"joined".equals(update.getString("memberUpdate"))) {
			throw new SSLPeerUnverifiedException("Unrecognized Discovery member update");
		}
		var member = membership.requireUpdate(update);
		var peer = ClusterNode.fromJson(update);
		var socket = arriving.get(member.id());
		if (!announced.contains(member.id()) || socket == null || !socket.isActive() || !member.id().equals(socket.clusterPeerId())
				|| Boolean.TRUE.equals(peer.attribute("isHttpDiscoveryServer"))
				|| cluster().getNodeById(member.id()) != null) {
			throw new SSLPeerUnverifiedException("Discovery member was not prepared");
		}
		verifyMeshPeer(socket, member.id(), false);
		arriving.remove(member.id());
		announced.remove(member.id());
		peer.setComSocket(socket);
		cluster().getNodes().put(member.id(), peer);
		var communication = cluster().getCommunicationSpi();
		communication.getCommClients().put(member.id(), socket);
		socket.handler(communication.getMessageReceiveHandler()::handle);
		socket.config().setAutoRead(true);
		cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, peer);
		if (!socket.isActive() || cluster().getNodeById(member.id()) != peer || peer.getComSocket() != socket
				|| communication.getCommClients().get(member.id()) != socket) {
			throw new SSLPeerUnverifiedException("Discovery member disconnected during admission");
		}
		replyMemberUpdate(message, member, "applied");
	}

	private void replyMemberUpdate(AbstractInteractMessage message, HttpDiscoveryMembers.Member member, String phase) {
		message.setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST_OK).setNodeId(getContext().id());
		var ack = member.write(new JsonObject().put("memberUpdate", phase).put("id", member.id())).toBuffer();
		try {
			message.replySuccess(ack);
		} finally {
			ack.release();
		}
	}

	@Override
	public synchronized void processJoinRequest(AbstractInteractMessage message) {
		if (stopped) return;
		if (localMemberUri != null) {
			try {
				receiveMemberUpdate(message);
			} catch (SSLPeerUnverifiedException rejected) {
				// A delayed or unauthenticated message cannot replace the live binding.
				if (message.getSocket() != null && message.getSocket().isActive() && !message.isTerminated()) {
					message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST_OK)
							.replyFail("Discovery member update rejected");
				}
			} catch (Exception rejected) {
				if (message.getSocket() != null) message.getSocket().close();
			}
			return;
		}
		try {
			// Payload is expected to be a single node definition (JsonObject) for the
			// joining node.
			JsonObject jo;
			try {
				jo = message.deserializePayload();
			} catch (Exception e) {
				// Fallback: old senders might send raw string json
				jo = new JsonObject(message.getPayload().toString());
			}

			if (jo == null) {
				try {
					message.setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST_OK);
					message.replySuccess(
							Buffer.buffer(new JsonObject().put("ok", false).put("cause", "empty payload")));
				} catch (Exception ignore) {
				}
				return;
			}

			ClusterNode node = ClusterNode.fromJson(jo);
			if (node == null || node.id() == null) {
				try {
					message.setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST_OK);
					message.replySuccess(
							Buffer.buffer(new JsonObject().put("ok", false).put("cause", "missing nodeId")));
				} catch (Exception ignore) {
				}
				return;
			}

			// Idempotent membership update: do NOT create sockets here.
			ClusterNode existing = cluster().getNodes().get(node.id());
			if (existing == null) {
				cluster().getNodes().put(node.id(), node);
				try {
					cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, node);
				} catch (Exception ignore) {
				}
			} else {
				// Merge a couple of fields (safe updates)
				try {
					if (node.getName() != null) {
						existing.setName(node.getName());
					}
					if (node.getComAddress() != null) {
						existing.setComAddress(node.getComAddress());
					}
					if (node.getAttributes() != null) {
						existing.setAttributes(node.getAttributes());
					}
				} catch (Exception ignore) {
				}
			}

			// Reply OK (best-effort)
			try {
				message.setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST_OK);
				message.replySuccess(Buffer.buffer(new JsonObject().put("ok", true).put("nodeId", node.id())));
			} catch (Exception ignore) {
			}
		} catch (Exception e) {
			try {
				message.replyFail(e);
			} catch (Exception ignore) {
			}
			getContext().logger().error(e);
		}
	}

	@Override
	public synchronized void processLeaveRequest(AbstractInteractMessage message) {
		if (localMemberUri == null || stopped) return;
		try {
			verifyUpdateSender(message);
			var member = membership.requireUpdate(readIdentityUpdate(message));
			membership.remove(member);
			announced.remove(member.id());
			var pending = arriving.remove(member.id());
			if (pending != null) pending.close();
			var peer = cluster().getNodes().remove(member.id());
			if (peer != null) {
				var socket = peer.getComSocket();
				if (socket != null) {
					cluster().getCommunicationSpi().getCommClients().remove(member.id(), socket);
					socket.close();
				}
				cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, peer);
			}
		} catch (SSLPeerUnverifiedException | IllegalArgumentException rejected) {
			// An obsolete departure cannot evict a member that has since rejoined.
		}
	}

	@Override
	public void notifyForNewNode(String nodeId) {
		// no-op (to be implemented)
	}

	@Override
	public void resetCommPort(Handler<AsyncResult<Void>> handler) {
		transportReady = false;
		try {
			prepareTransport();
			transportReady = true;
		} catch (Exception invalid) {
			handler.handle(Future.failedFuture(new IllegalArgumentException("Invalid HTTP Discovery transport", invalid)));
			return;
		}
		handler.handle(Future.succeededFuture());
	}

	private void prepareTransport() throws Exception {
		var client = httpDiscoveryClient.getHttpClientConfig();
		var serverConfig = httpDiscoveryServerConfig;
		if (discoveryURL == null || client == null || discoveryURL.getHost().isBlank()
				|| discoveryURL.getPort() < 0 || discoveryURL.getPort() > 65535
				|| (!isServer() && discoveryURL.getPort() == 0)) {
			throw new IllegalArgumentException("An HTTP Discovery endpoint with an explicit port is required");
		}
		if (localDevelopment()) {
			if (!"http".equalsIgnoreCase(discoveryURL.getProtocol()) || client.isSsl()
					|| client.getKeyStoreConfig() != null || client.getTrustStoreConfig() != null
					|| client.getProxyConfig() != null || serverConfig != null && (serverConfig.isSsl()
					|| serverConfig.getKeyStoreConfig() != null || serverConfig.getTrustStoreConfig() != null)) {
				throw new IllegalArgumentException("Configure mutual TLS on both Discovery and Node TCP");
			}
			loopbackHost(discoveryURL.getHost());
			if (serverConfig != null) serverConfig.setHost(loopbackHost(serverConfig.getHost()));
			return;
		}

		if (!"https".equalsIgnoreCase(discoveryURL.getProtocol())) {
			throw new IllegalArgumentException("HTTP Discovery requires HTTPS");
		}
		if (client == pendingSpiTls) {
			pendingSpiTls = null;
			var spi = getConfig().getClientConfig();
			if (spi == getConfig().getHttpDiscoveryClientConfig() && spi.isSsl()
					&& spi.getKeyStoreConfig() != null && spi.getTrustStoreConfig() != null
					&& client.getKeyStoreConfig() == null && client.getTrustStoreConfig() == null) {
				client.setKeyStoreConfig(spi.getKeyStoreConfig().copy());
				client.setTrustStoreConfig(spi.getTrustStoreConfig().copy());
				client.setSsl(spi.isSsl());
			}
		}
		// The application installs the cluster stores after constructing Discovery.
		var clusterTls = cluster().getClusterConfig().getSslConfiguration();
		if (clusterTls.isSsl()) {
			if (clusterTls.getTrustStorePassword() == null) {
				throw new SSLPeerUnverifiedException("Cluster trust store credentials are required");
			}
			var settings = getConfig().getClientConfig();
			if (getConfig().getHttpDiscoveryClientConfig() == null) {
				client.setKeyStoreConfig(settings.getKeyStoreConfig());
				client.setTrustStoreConfig(settings.getTrustStoreConfig());
			}
			// Only an unconfigured listener inherits the whole cluster TLS configuration.
			// Never complete a partial listener identity with another endpoint's trust store.
			if (serverConfig != null && serverConfig.getSslConfiguration() == null
					&& serverConfig.getKeyStoreConfig() == null && serverConfig.getTrustStoreConfig() == null) {
				var listener = getConfig().getServerConfig();
				serverConfig.setSsl(true);
				serverConfig.setKeyStoreConfig(listener.getKeyStoreConfig());
				serverConfig.setTrustStoreConfig(listener.getTrustStoreConfig());
			}
		}
		if (!client.isSsl() || client.isTrustAll() || getConfig().isTrustAll() || getConfig().getClientConfig().isTrustAll()
				|| client.getKeyStoreConfig() == null || client.getTrustStoreConfig() == null) {
			throw new SSLPeerUnverifiedException("HTTP Discovery requires a client identity and explicit trust");
		}
		client.setHostnameVerification(true);
		if (serverConfig != null) {
			if (!(serverConfig instanceof HttpDiscoveryServerConfig) || !serverConfig.isSsl()
					|| serverConfig.getClientAuth() != ClientAuth.REQUIRE || serverConfig.getKeyStoreConfig() == null
					|| serverConfig.getTrustStoreConfig() == null) {
				throw new SSLPeerUnverifiedException("HTTP Discovery requires mutual TLS on the listener");
			}
		}
		var clusterConfig = cluster().getClusterConfig();
		var node = clusterConfig.getCommunicationSpiConfig();
		if (!node.isRequirePeerAuthentication() || node.getClientConfig().isTrustAll()
				|| node.getServerConfig().getClientAuth() != ClientAuth.REQUIRE) {
			throw new SSLPeerUnverifiedException("Authenticated HTTP Discovery requires verified Node TCP");
		}
		String clusterId = clusterConfig.getClusterId();
		if (clusterId == null || !UUID.fromString(clusterId).toString().equals(clusterId)) {
			throw new SSLPeerUnverifiedException("Discovery requires a canonical cluster UUID");
		}
		localMemberUri = serverConfig == null ? selectIdentity(client) : selectIdentity(client, serverConfig);
		membership = new HttpDiscoveryMembers(clusterId, getContext().id(), localMemberUri);
	}

	SocketAddress checkDestination(SocketAddress target, HttpClientConfig client) {
		if (!transportReady) throw new IllegalStateException("Discovery transport is unavailable");
		if (localDevelopment() && !client.isSsl() && client.getProxyConfig() == null) {
			return SocketAddress.inetSocketAddress(target.port(), loopbackHost(target.host()));
		}
		if (!client.isSsl() || client.isTrustAll() || !client.isHostnameVerification()
				|| client.getKeyStoreConfig() == null || client.getTrustStoreConfig() == null) {
			throw new IllegalArgumentException("HTTP Discovery requires authenticated HTTPS");
		}
		return target;
	}

	synchronized void checkConnection(Channel channel) throws SSLPeerUnverifiedException {
		var tls = channel.pipeline().get(SslHandler.class);
		if (tls != null && !"HTTPS".equals(tls.engine().getSSLParameters().getEndpointIdentificationAlgorithm())) {
			throw new SSLPeerUnverifiedException("HTTP Discovery requires endpoint verification");
		}
		String remote = peerUri(channel);
		if (stopped || coordinatorUri != null && !coordinatorUri.equals(remote)) {
			throw new SSLPeerUnverifiedException("HTTP Discovery coordinator changed during join");
		}
		coordinatorUri = remote;
	}

	String peerUri(Channel channel) throws SSLPeerUnverifiedException {
		if (channel == null || !channel.isActive()) {
			throw new SSLPeerUnverifiedException("Discovery requires an active connection");
		}
		var tls = channel.pipeline().get(SslHandler.class);
		if (tls != null) {
			var engine = tls.engine();
			if (engine.getUseClientMode()
					? !"HTTPS".equals(engine.getSSLParameters().getEndpointIdentificationAlgorithm())
					: !engine.getNeedClientAuth()) {
				throw new SSLPeerUnverifiedException("Discovery requires peer and endpoint verification");
			}
		}
		var verified = transportIdentity(channel);
		return verified == null ? null : verified.remoteMember();
	}

	boolean authenticatedMesh() {
		return localMemberUri != null;
	}

	synchronized HttpDiscoveryMesh.Offer installMemberList(JsonArray list, String coordinatorId, String token,
			HttpDiscoveryMesh.Offer retry) throws SSLPeerUnverifiedException {
		if (localMemberUri == null) return null;
		if (stopped || activeServer || coordinatorUri == null) {
			throw new SSLPeerUnverifiedException("Missing authenticated HTTPS coordinator");
		}
		// Resume only the unchanged, authenticated offer from this retry chain. Never reinstall its generation.
		String snapshot = list.encode();
		if (retry != null && membership.unchangedSinceInstall(retry.owner())
				&& retry.token().equals(token) && retry.members().equals(snapshot)
				&& retry.owner().id().equals(coordinatorId) && retry.owner().uri().equals(coordinatorUri)
				&& (!admitted || recovering) && cluster().getNodeById(coordinatorId) == null) {
			return retry;
		}
		membership.install(list, coordinatorId, coordinatorUri);
		return new HttpDiscoveryMesh.Offer(token, snapshot, membership.coordinator());
	}

	synchronized void verifyMeshPeer(Channel channel, String peerId, boolean coordinator) throws SSLPeerUnverifiedException {
		if (localMemberUri == null) return;
		if (stopped || coordinatorUri == null) throw new SSLPeerUnverifiedException("Missing Discovery coordinator");
		membership.requirePeer(peerId, peerUri(channel), coordinator);
	}

	@Override
	public synchronized MemberConnection currentMemberConnection(String peerId, TCPMessageSocket socket) {
		if (localMemberUri == null || !admitted || activeServer || stopped || recovering || coordinatorUri == null
				|| peerId == null || socket == null || !socket.isActive() || !peerId.equals(socket.clusterPeerId())
				|| announced.contains(peerId) || arriving.containsKey(peerId)) return null;
		var owner = membership.coordinator();
		if (owner == null || !coordinatorUri.equals(owner.uri())) return null;
		var coordinator = cluster().getNodeById(owner.id());
		var peer = cluster().getNodeById(peerId);
		if (coordinator == null || coordinator.getComSocket() == null || !coordinator.getComSocket().isActive()
				|| peer == null || peer.getComSocket() != socket
				|| cluster().getCommunicationSpi().getCommClients().get(peerId) != socket) return null;
		try {
			var member = membership.currentPeer(peerId, peerUri(socket), false);
			return new MemberConnection(localMemberUri, member.uri(), peerId, member.generation(), socket);
		} catch (SSLPeerUnverifiedException rejected) {
			return null;
		}
	}

	private void clearMemberBindings() {
		if (membership != null) membership.clear();
		announced.clear();
		var sockets = List.copyOf(arriving.values());
		arriving.clear();
		sockets.forEach(TCPMessageSocket::close);
	}

	private boolean matchesJoin(JoinAttempt attempt, Channel channel) {
		if (attempt == null) return false;
		try {
			return java.util.Objects.equals(attempt.memberUri, peerUri(channel));
		} catch (SSLPeerUnverifiedException rejected) {
			return false;
		}
	}

	@Override
	public synchronized void reConnectToDiscovery() {
		if (stopped || activeServer || recovering || !admitted) return;
		recovering = true;
		connectHttpDiscoveryServerV2(true, 0, result -> {
			synchronized (this) { recovering = false; }
			if (stopped) return;
			if (result.succeeded()) getContext().logger().info("Rejoined the HTTP Discovery coordinator");
			else getContext().logger().error(result.cause());
		});
	}

	@Override
	public synchronized void leaveNode(Node node) {
		if (stopped || !(node instanceof ClusterNode peer) || peer.id().equals(getContext().id())) return;
		var connection = peer.getComSocket();
		if (connection != null && connection.isActive()) return;
		if (!cluster().getNodes().remove(peer.id(), peer)) return;
		if (connection != null) cluster().getCommunicationSpi().getCommClients().remove(peer.id(), connection);
		JoinAttempt attempt = joinsByNode.get(peer.id());
		if (attempt != null && attempt.member == peer) removeJoin(attempt);
		try {
			cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, peer);
		} finally {
			tryActivateNextJoin();
		}
		if (Boolean.TRUE.equals(peer.attribute("isHttpDiscoveryServer"))) {
			if (localMemberUri != null) {
				clearMemberBindings();
				for (var other : cluster().getRemoteNodes()) {
					if (other.getComSocket() != null) other.getComSocket().close();
				}
			}
			if (isServer()) start(result -> {
				if (result.failed() && !stopped) getContext().logger().error(result.cause());
			});
			else reConnectToDiscovery();
		}
	}

	private boolean isProvisional(ClusterNode node) {
		JoinAttempt attempt = joinsByNode.get(node.id());
		return attempt != null && attempt.stage == JoinStage.CONNECTING && attempt.provisional && attempt.member == node;
	}

	@Override
	public EventBusRegistryService getEventBusRegistryService() {
		return evetBusRegistryService;
	}

	@Override
	public JsonArray generateJoinRequest() throws Exception {
		return generateJoinRequest(false);
	}

	/**
	 * Membership list generation.
	 *
	 * @param reconnect when true, return only the discovery server node as a
	 *                  member.
	 * @return the generate join request result
	 * @throws Exception the operation reports an error
	 */
	public synchronized JsonArray generateJoinRequest(boolean reconnect) throws Exception {
		List<ClusterNode> nodes = new ArrayList<>();

		// Always include local context (discovery server)
		nodes.add(getContext());

		// Reconnect optimization: only return discovery server entry so client only
		// (re)creates the missing socket to discovery.
		if (reconnect) {
			JsonArray result = new JsonArray();
			result.add(generateJoinEntry(getContext()));
			return result;
		}

		if (isActiveServer()) {
			for (ClusterNode n : cluster().getAllNodes()) {
				if (n == null || n.id() == null) {
					continue;
				}
				if (n.id().equals(getContext().id()) || isProvisional(n)) {
					continue;
				}
				nodes.add(n);
			}
		}

		JsonArray result = new JsonArray();
		for (ClusterNode n : nodes) {
			result.add(generateJoinEntry(n));
		}
		return result;
	}

	private JsonObject generateJoinEntry(ClusterNode clusterNode) throws Exception {
		SocketAddress rawComAddress = clusterNode.getComAddress();
		if (rawComAddress != null && rawComAddress.host() != null && rawComAddress.host().contains("/")) {
			rawComAddress = SocketAddress.inetSocketAddress(rawComAddress.port(),
					UtilNetwork.availableIpAddressFromSubnet(rawComAddress.host()).getHostName());
		}

		var entry = new JsonObject().put("id", clusterNode.id()).put("clusterName", clusterNode.getClusterName())
				.put("cacheReplicationIdentity", clusterNode.getCacheReplicationIdentity())
				.put("nodeType", clusterNode.nodeType() != null ? clusterNode.nodeType().value : null)
				.put("addresses", clusterNode.addresses()).put("joinTime", clusterNode.getJoinTime())
				.put("comAddress", rawComAddress).put("name", clusterNode.getName())
				.put("attributes", clusterNode.getAttributes());
		if (localMemberUri == null || !activeServer) return entry;
		if (clusterNode == getContext()) {
			// Both a direct offer and the polled member list carry the same admission window.
			if (activeJoin != null && activeJoin.stage == JoinStage.CONNECTING) {
				entry.put(HttpDiscoveryMesh.JOIN_TIMEOUT_MILLIS, activeJoin.joinTimeoutMillis);
			}
			return new HttpDiscoveryMembers.Member(clusterNode.id(), localMemberUri, generation).write(entry);
		}
		var attempt = joinsByNode.get(clusterNode.id());
		if (attempt == null || attempt.member != clusterNode || attempt.memberUri == null) {
			throw new SSLPeerUnverifiedException("Discovery member has no authenticated admission");
		}
		return new HttpDiscoveryMembers.Member(clusterNode.id(), attempt.memberUri, attempt.generation).write(entry);
	}

	/**
	 * Enqueue a join request and return a token.
	 *
	 * Discovery-server-only: processes one joining node at a time.
	 *
	 * @param joinEntry join entry for this operation
	 * @return the enqueue join request result
	 */
	public synchronized String enqueueJoinRequest(JsonObject joinEntry) {
		return enqueueJoinRequest(joinEntry, null);
	}

	private String enqueueJoinRequest(JsonObject joinEntry, String memberUri) {
		if (!activeServer || stopped) throw new IllegalStateException("Discovery coordinator is unavailable");
		if (localMemberUri != null && memberUri == null) throw new IllegalArgumentException("Authenticated join required");
		ClusterNode candidate = ClusterNode.fromJson(joinEntry);
		if (candidate.id() == null || candidate.id().isBlank() || candidate.id().equals(getContext().id())
				|| candidate.getComAddress() == null) throw new IllegalArgumentException("Invalid Discovery join member");

		if (localDevelopment()) loopbackHost(candidate.getComAddress().host());
		boolean reconnect = Boolean.TRUE.equals(joinEntry.getBoolean("reconnect"));
		if (memberUri != null) {
			if (Boolean.TRUE.equals(candidate.attribute("isHttpDiscoveryServer"))) {
				throw new IllegalArgumentException("A joining member cannot claim the coordinator role");
			}
			for (var existing : joinsByNode.values()) {
				if (candidate.id().equals(existing.candidate.id()) != memberUri.equals(existing.memberUri)) {
					throw new IllegalArgumentException("Discovery member identity is already in use");
				}
			}
		}
		JoinAttempt previous = joinsByNode.get(candidate.id());
		if (previous != null && currentJoin(previous.token) != null) {
			if (previous.stage != JoinStage.DONE || (!reconnect || localMemberUri != null) && hasMeshConnection(candidate)) return previous.token;
			if (localMemberUri != null && previous.member.getComSocket() != null && previous.member.getComSocket().isActive()) {
				throw new IllegalArgumentException("Discovery member already has a live connection");
			}
			if (localMemberUri != null) cluster().getNodes().remove(candidate.id(), previous.member);
			removeJoin(previous);
		}

		JoinAttempt attempt = new JoinAttempt(candidate, reconnect, memberUri);
		joinsByToken.put(attempt.token, attempt);
		joinsByNode.put(candidate.id(), attempt);
		if (reconnect && localMemberUri == null) {
			beginJoin(attempt);
		} else {
			joinQueue.addLast(attempt);
			armJoinTimeout(attempt, QUEUE_WAIT_MILLIS);
			tryActivateNextJoin();
		}
		return attempt.token;
	}

	synchronized boolean ownsJoin(String token, Channel channel) throws SSLPeerUnverifiedException {
		String caller = peerUri(channel);
		var attempt = joinsByToken.get(token);
		// Unknown tokens and tokens owned by another member have the same response.
		return attempt != null && java.util.Objects.equals(attempt.memberUri, caller);
	}

	synchronized JsonObject acceptJoinRequest(JsonObject joinEntry) throws Exception {
		return acceptJoinRequest(joinEntry, null);
	}

	synchronized JsonObject acceptJoinRequest(JsonObject joinEntry, Channel channel) throws Exception {
		String token = localMemberUri == null ? enqueueJoinRequest(joinEntry)
				: enqueueJoinRequest(joinEntry, peerUri(channel));
		JoinAttempt attempt = joinsByToken.get(token);
		if (attempt == null) throw new IllegalStateException("Discovery membership preparation failed");
		var response = new JsonObject().put("status", "accepted").put("token", token);
		if (attempt.stage == JoinStage.PENDING) response.put(JOIN_STATUS_WAIT_MILLIS, MAX_JOIN_STATUS_WAIT_MILLIS);
		else response.put("members", generateJoinRequest());
		return response;
	}

	/**
	 * Holds one response on a closing HTTP channel while a join is queued. The slot
	 * stays owned by that response through the last write or channel disposal.
	 */
	synchronized boolean awaitJoinStatus(String token, long requestedMillis, HttpServerResponse response) {
		if (stopped || !activeServer || requestedMillis <= 0 || response.isKeepAlive()) return false;
		var channel = response.getChannelContext().channel();
		var requests = channel.pipeline().get(JoinStatusChannel.class);
		if (!channel.isActive() || requests == null || !requests.canHold()
				|| heldJoinStatuses.size() >= MAX_HELD_JOIN_STATUSES) return false;
		var attempt = currentJoin(token);
		if (attempt == null || attempt.stage != JoinStage.PENDING || attempt.statusWaiter != null) return false;

		var waiter = new JoinStatusWaiter(attempt, response);
		try {
			waiter.timer = channel.eventLoop().schedule(() -> wakeJoinStatus(waiter),
					Math.min(requestedMillis, MAX_JOIN_STATUS_WAIT_MILLIS), TimeUnit.MILLISECONDS);
		} catch (RejectedExecutionException closed) {
			return false;
		}
		attempt.statusWaiter = waiter;
		heldJoinStatuses.add(waiter);
		requests.held = true;
		waiter.close = ignored -> releaseJoinStatus(waiter);
		channel.closeFuture().addListener(waiter.close);
		return true;
	}

	private synchronized void wakeJoinStatus(JoinStatusWaiter waiter) {
		if (waiter == null || !heldJoinStatuses.contains(waiter) || waiter.dispatched) return;
		waiter.dispatched = true;
		waiter.timer.cancel(false);
		try {
			var loop = waiter.channel.eventLoop();
			waiter.timer = loop.schedule(() -> waiter.channel.close(),
					Math.max(0, waiter.deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
			loop.execute(() -> writeHeldJoinStatus(waiter));
		} catch (RejectedExecutionException closed) {
			waiter.channel.close();
			if (!waiter.channel.isActive()) releaseJoinStatus(waiter);
		}
	}

	private synchronized void writeHeldJoinStatus(JoinStatusWaiter waiter) {
		if (!heldJoinStatuses.contains(waiter)) return;
		if (!waiter.channel.isActive() || System.nanoTime() - waiter.deadline >= 0) {
			waiter.channel.close();
			return;
		}
		var status = getJoinStatus(waiter.attempt.token);
		waiter.submitted = true;
		try {
			var write = HttpDiscoveryControllersV2.writeJoinStatus(waiter.response, status, true);
			write.addListener(written -> {
				if (written.isSuccess()) releaseJoinStatus(waiter);
				else waiter.channel.close();
			});
		} catch (RuntimeException failure) {
			waiter.channel.close();
		}
	}

	private synchronized void releaseJoinStatus(JoinStatusWaiter waiter) {
		if (!heldJoinStatuses.remove(waiter)) return;
		if (waiter.attempt.statusWaiter == waiter) waiter.attempt.statusWaiter = null;
		waiter.timer.cancel(false);
		waiter.channel.closeFuture().removeListener(waiter.close);
		if (!waiter.submitted) waiter.response.release();
	}


	/**
	 * Returns the current join status.
	 * @param token join token
	 * @return status, or null when the token is no longer tracked
	 */
	public synchronized JsonObject getJoinStatus(String token) {
		JoinAttempt attempt = currentJoin(token);
		if (attempt == null) return null;
		var status = attempt.progress == null ? new JsonObject() : new JsonObject(new HashMap<>(attempt.progress.toMap()));
		status.put("token", token).put("nodeId", attempt.candidate.id()).put("status", switch (attempt.stage) {
			case PENDING -> "pending";
			case CONNECTING -> "connecting";
			case DONE -> "done";
		});
		if (attempt.stage != JoinStage.PENDING) {
			try {
				status.put("result", generateJoinRequest());
			} catch (Exception failure) {
				status.put("resultError", failure.getMessage());
			}
		}
		return status;
	}

	/**
	 * Tests whether the supplied token is currently at the head of the join queue.
	 * @param token join token
	 * @return whether the join is active
	 */
	public synchronized boolean isJoinActive(String token) {
		return activeJoin != null && activeJoin.token.equals(token) && currentJoin(token) != null;
	}
}
