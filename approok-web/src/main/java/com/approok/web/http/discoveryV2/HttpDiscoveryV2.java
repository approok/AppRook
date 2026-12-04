package com.approok.web.http.discoveryV2;

import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.commons.lang3.SerializationUtils;

import com.approok.core.Context;
import com.approok.core.Node;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.AbstractDiscovery;
import com.approok.core.cluster.discovery.DefaultEventBusRegistryService;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.cluster.discovery.EventBusRegistryService;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import com.approok.core.utils.UtilNetwork;
import com.approok.core.utils.WiUUID;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.HttpRouter;

import io.netty.channel.ChannelFuture;
import io.netty.handler.codec.http.HttpScheme;

/**
 * V2 rewrite of HTTP-based discovery.
 * 
 * Intentionally minimal scaffolding: we will add behavior step-by-step.
 */
public class HttpDiscoveryV2 extends AbstractDiscovery {

	private final HttpDiscoveryClientV2 httpDiscoveryClient;
	private HttpServerConfig httpDiscoveryServerConfig;
	private boolean server;
	private URL discoveryURL;

	// Server-side scaffolding
	/** HTTP server. */
	protected HttpServer httpServer;
	/** HTTP router. */
	protected HttpRouter httpRouter;
	private volatile boolean activeServer;
	private volatile boolean stopped;
	private final DiscoveryChannelCatalog channelCatalog;

	private final Map<String, JsonObject> joinStatusByToken = new ConcurrentHashMap<>();
	private final Map<String, String> tokenByNodeId = new ConcurrentHashMap<>();
	private final Deque<String> joinTokenQueue = new ArrayDeque<>();
	private volatile String activeJoinToken;
	private DefaultEventBusRegistryService evetBusRegistryService;

	private final java.util.concurrent.atomic.AtomicInteger mReConnectAttempt = new java.util.concurrent.atomic.AtomicInteger(
			0);

	private final java.util.Set<String> finalizedJoinTokens = java.util.concurrent.ConcurrentHashMap.newKeySet();

	/**
	 * Creates a HTTP discovery v2 with the supplied hosting AppRook context and configuration.
	 *
	 * @param context hosting AppRook context
	 * @param config settings to use
	 */
	public HttpDiscoveryV2(Context context, DiscoveryConfig config) {
		this.httpDiscoveryClient = new HttpDiscoveryClientV2(context);
		this.channelCatalog = new DiscoveryChannelCatalog(context);
		this.evetBusRegistryService = new DefaultEventBusRegistryService(context);
		super(context, config);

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
				URL url = new URL(scheme + "://" + httpDiscoveryServerConfig.getHost() + ":"
						+ httpDiscoveryServerConfig.getPort() + rootPath);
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

		httpDiscoveryClient.setHttpClientConfig(clientConfig);
	}

	/** {@return the HTTP discovery client} */
	public HttpDiscoveryClientV2 getHttpDiscoveryClient() {
		return httpDiscoveryClient;
	}

	/** {@return whether server is set} */
	public boolean isServer() {
		return server;
	}

	/** {@return whether active server is set} */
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
							joinTokenQueue.clear();
							joinStatusByToken.clear();
							tokenByNodeId.clear();
						} catch (Exception ignore) {
						}

						activeJoinToken = null;

						connectHttpDiscoveryServerV2(false, handler);
					} else {
						// No other server reachable -> start local discovery server.
						try {
							// Ensure SSL config aligns with cluster.
							if (httpDiscoveryServerConfig != null
									&& httpDiscoveryServerConfig.getSslConfiguration() == null
									&& cluster().getClusterConfig().getSslConfiguration().isSsl()) {
								httpDiscoveryServerConfig.setSsl(true);
								httpDiscoveryServerConfig
										.setSslConfiguration(cluster().getClusterConfig().getSslConfiguration());
							}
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
		connectHttpDiscoveryServerV2(false, handler);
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

	private synchronized void listen(HttpServer server, DiscoveryDocs docs, Handler<AsyncResult<Void>> handler) {
		if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
		try {
			if (docs != null) docs.install(server);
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
		stopped = true;
		activeServer = false;
		channelCatalog.close();
		HttpServer owned = httpServer;
		if (owned == null) handler.handle(Future.succeededFuture());
		else owned.stopGracefully().onComplete(closed -> {
			if (closed.failed()) handler.handle(closed);
			else owned.getEventLoopGroup().terminationFuture().addListener(done ->
					handler.handle(done.isSuccess() ? Future.succeededFuture() : Future.failedFuture(done.cause())));
		});
	}

	private void connectHttpDiscoveryServerV2(boolean reconnect, Handler<AsyncResult<Void>> handler) {
		if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
		try {
			httpDiscoveryClient.sendDiscoveryRequest(reconnect, arDisc -> {
				if (arDisc.succeeded()) {
					mReConnectAttempt.set(0);
					joinAndMesh(reconnect, handler);
				} else {
					scheduleReconnect(handler, reconnect, arDisc.cause());
				}
			});
		} catch (Exception e) {
			scheduleReconnect(handler, reconnect, e);
		}
	}

	private void joinAndMesh(Handler<AsyncResult<Void>> handler) {
		joinAndMesh(false, handler);
	}

	private void joinAndMesh(boolean reconnect, Handler<AsyncResult<Void>> handler) {
		try {
			JsonObject selfEntry = generateJoinEntry(getContext());
			if (reconnect) {
				selfEntry.put("reconnect", true);
			}
			JsonArray joinReq = new JsonArray().add(selfEntry);
			httpDiscoveryClient.requestJoin(joinReq, arResp -> {
				if (arResp.failed()) {
					scheduleReconnect(handler, reconnect, arResp.cause());
					return;
				}

				JsonObject resp = arResp.result();
				String token = resp != null ? resp.getString("token") : null;
				if (token == null || token.isEmpty()) {
					scheduleReconnect(handler, reconnect, new IllegalStateException("Join token missing"));
					return;
				}

				if (reconnect) {
					// Reconnect path: server returned the full member list (same as normal join).
					// Run the full mesh so this node re-establishes comm sockets to ALL cluster
					// members, not just discovery. The only difference from a normal join is that
					// we skip cache sync at the end — data is assumed to still be in sync.
					final HttpDiscoveryMesh[] meshRefR = new HttpDiscoveryMesh[1];

					Handler<AsyncResult<Void>> reconnectMeshDone = arMesh -> {
						if (arMesh.succeeded()) {
							try {
								HttpDiscoveryMesh mesh = meshRefR[0];
								getContext().logger()
										.info("[HTTP-DISCOVERY-V2][RECONNECT][MESH_DONE] token=" + token + " nodeId="
												+ getContext().id() + " total="
												+ (mesh != null ? mesh.getLastTotal() : -1) + " success="
												+ (mesh != null ? mesh.getLastSuccess() : -1) + " fail="
												+ (mesh != null ? mesh.getLastFail() : -1));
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
						HttpDiscoveryMesh mesh = new HttpDiscoveryMesh(this);
						meshRefR[0] = mesh;
						mesh.build(token, reconnectMembers, reconnectMeshDone);
					} else {
						// No members yet — poll (same as normal join pending case)
						httpDiscoveryClient.waitForJoinResult(token, 1000, 120000, arList -> {
							if (arList.failed()) {
								scheduleReconnect(handler, reconnect, arList.cause());
								return;
							}
							HttpDiscoveryMesh mesh = new HttpDiscoveryMesh(this);
							meshRefR[0] = mesh;
							mesh.build(token, arList.result(), reconnectMeshDone);
						});
					}
					return;
				}

				// --- Normal join path below ---
				final HttpDiscoveryMesh[] meshRef = new HttpDiscoveryMesh[1];
				final HttpDiscoveryMesh[] meshRefFinal = meshRef;

				Handler<AsyncResult<Void>> meshDoneHandler = arMesh -> {
					if (arMesh.succeeded()) {
						try {
							HttpDiscoveryMesh mesh = meshRefFinal[0];
							getContext().logger()
									.info("[HTTP-DISCOVERY-V2][MESH_DONE] token=" + token + " nodeId="
											+ getContext().id() + " total=" + (mesh != null ? mesh.getLastTotal() : -1)
											+ " success=" + (mesh != null ? mesh.getLastSuccess() : -1) + " fail="
											+ (mesh != null ? mesh.getLastFail() : -1));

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
					HttpDiscoveryMesh mesh = new HttpDiscoveryMesh(this);
					meshRef[0] = mesh;
					mesh.build(token, members, meshDoneHandler);
					return;
				}

				httpDiscoveryClient.waitForJoinResult(token, 1000, 120000, arList -> {
					if (arList.failed()) {
						scheduleReconnect(handler, reconnect, arList.cause());
						return;
					}

					JsonArray nodesArr = arList.result();
					HttpDiscoveryMesh mesh = new HttpDiscoveryMesh(this);
					meshRef[0] = mesh;
					mesh.build(token, nodesArr, meshDoneHandler);
				});
			});
		} catch (Exception e) {
			scheduleReconnect(handler, reconnect, e);
		}
	}

	private void scheduleReconnect(Handler<AsyncResult<Void>> handler, boolean reconnect, Throwable cause) {
		try {
			long interval = getConfig() != null ? getConfig().getReconnectInterval() : 5000;
			if (interval <= 0) {
				interval = 5000;
			}

			int maxAttempts = getConfig() != null ? getConfig().getReconnectAttempts() : -1;
			int attempt = mReConnectAttempt.getAndIncrement();
			if (maxAttempts != -1 && attempt >= maxAttempts) {
				handler.handle(Future.failedFuture("Attempt to reconnect to discovery server failed."));
				return;
			}

			getContext().logger().error("[HTTP-DISCOVERY-V2] Discovery server not reachable. Retrying in "
					+ (interval / 1000) + " seconds" + (cause != null ? " -> " + cause.getMessage() : ""));

			getContext().timer(t -> connectHttpDiscoveryServerV2(reconnect, handler), interval);
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	private synchronized void tryActivateNextJoin() {
		if (!isActiveServer()) {
			return;
		}
		if (activeJoinToken != null) {
			return;
		}

		String next = joinTokenQueue.pollFirst();
		if (next == null) {
			return;
		}
		activeJoinToken = next;
		JsonObject st = joinStatusByToken.get(next);
		if (st == null) {
			st = new JsonObject().put("token", next);
			joinStatusByToken.put(next, st);
		}
		st.put("status", "connecting");

		// Populate the member list now so the waiting node's joinStatus polling
		// immediately receives a result and can start its mesh without another
		// round-trip.
		try {
			st.put("result", generateJoinRequest());
		} catch (Exception e) {
			getContext().logger()
					.warn("[HTTP-DISCOVERY-V2] tryActivateNextJoin: generateJoinRequest failed -> " + e.getMessage());
		}
	}

	private synchronized void completeActiveJoin(String token, JsonObject finalStatus) {
		if (token == null || !token.equals(activeJoinToken)) {
			return;
		}
		joinStatusByToken.put(token, finalStatus);
		activeJoinToken = null;
		tryActivateNextJoin();
	}

	@Override
	public void joinCluster(ClusterNode node, boolean createCommSocket, Handler<AsyncResult<ClusterNode>> handler) {
		// V2 rule: no socket creation here; only register membership.
		// IMPORTANT: topologyChanged is deferred until mesh is complete.
		try {
			if (node == null || node.id() == null) {
				handler.handle(Future.failedFuture(new IllegalArgumentException("node or nodeId is null")));
				return;
			}

			cluster().getNodes().put(node.id(), node);
			handler.handle(Future.succeededFuture(node));
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	public void createComSocket(SocketAddress comAddress, Handler<AsyncResult<TCPMessageSocket>> handler) {
		try {
			TCPClient client = new TCPClient(getContext(), getConfig().getClientConfig()).setRemoteAddress(comAddress);

			client.connect().onSuccess(clientSocket -> {

				try {
					clientSocket.handler(discMessage -> {
						if (discMessage.getCode() == TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED_OK) {
							handler.handle(Future.succeededFuture((TCPMessageSocket) clientSocket));
						}
						cluster().getCommunicationSpi().getMessageReceiveHandler().handle(discMessage);
					});

					clientSocket.onConnectionClosed(hndlrClose -> {
						cluster().getCommunicationSpi().onClientClosed().handle((TCPMessageSocket) hndlrClose);
					});

					TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED)
							.setNodeId(getContext().id()).setPayload(Buffer.buffer(""));

					ChannelFuture f = clientSocket.writeAndFlush(message.serialize().toComBuff());

					f.addListener(fut -> {
						if (!fut.isSuccess()) {
							client.close();
							handler.handle(Future.failedFuture(fut.cause()));
						}
					});

				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}

			}).onFailure(handleFail -> {
				handler.handle(Future.failedFuture(handleFail));
			});
		} catch (Exception e) {
			e.printStackTrace();
			handler.handle(Future.failedFuture(e));
		}
	}

	@Override
	public void processMeshStatus(AbstractInteractMessage message) {
		try {
			JsonObject payload = message.deserializePayload();

			String token = payload.getString("token");
			String nodeId = payload.getString("nodeId", message.getNodeId());

			// If this is the first mesh status from this node, register its incoming com
			// socket. Also replace if the existing socket is shut down (e.g. after
			// discovery
			// restart the old socket is closed and must be replaced with the new one).
			try {
				if (nodeId != null && message.getSocket() != null) {
					com.approok.core.socket.AbstractNetworkSocket<com.approok.core.message.AbstractInteractMessage> existing = cluster()
							.getCommunicationSpi().getCommClients().get(nodeId);
					boolean needsUpdate = existing == null
							|| (existing instanceof com.approok.core.socket.tcp.TCPMessageSocket ts && ts.isShutdown());
					if (needsUpdate) {
						cluster().getCommunicationSpi().getCommClients().put(nodeId, message.getSocket());
						try {
							ClusterNode n = cluster().getNodes().get(nodeId);
							if (n != null
									&& message.getSocket() instanceof com.approok.core.socket.tcp.TCPMessageSocket) {
								n.setComSocket((com.approok.core.socket.tcp.TCPMessageSocket) message.getSocket());
                                cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, n);
							}
						} catch (Exception ignore) {
						}
					}
				}
			} catch (Exception ignore) {
			}

			// token is mandatory; fallback to our map if possible
			if (token == null || token.isEmpty()) {
				token = nodeId != null ? tokenByNodeId.get(nodeId) : null;
			}
			if (token == null || token.isEmpty()) {
				getContext().logger().warn(
						"[HTTP-DISCOVERY-V2][MESH_STATUS] token missing. nodeId=" + nodeId + " payload=" + payload);
				try {
					message.replyFail(new IllegalArgumentException("token missing"));
				} catch (Exception ignore) {
				}
				return;
			}

			// Ensure we track nodeId->token
			if (nodeId != null) {
				tokenByNodeId.putIfAbsent(nodeId, token);
			}

			Integer total = payload.getInteger("total");
			Integer success = payload.getInteger("success");
			Integer fail = payload.getInteger("fail");

			// done can be computed if counts are present; otherwise use payload flag
			Boolean done = payload.getBoolean("done");
			if (done == null && total != null && success != null && fail != null) {
				done = (success + fail) >= total;
			}
			if (done == null) {
				done = false;
			}

			String lastTargetNodeId = payload.getString("lastTargetNodeId", payload.getString("current"));
			String lastStatus = payload.getString("lastStatus", payload.getString("status", "connecting"));
			String error = payload.getString("error");

			// Always ACK so sender doesn't time out waiting for response.
			try {
				JsonObject ack = new JsonObject().put("ok", true).put("token", token).put("nodeId", nodeId).put("done",
						done);
				message.setCode(TcpMessageCode.TCP_DISCOVERY_MESH_STATUS_ACK);
				message.replySuccess(ack.toBuffer());
			} catch (Exception ignore) {
				// don't fail processing if reply can't be sent
			}

			if (done) {
				boolean firstDone = false;
				try {
					firstDone = finalizedJoinTokens.add(token);
				} catch (Exception ignore) {
					firstDone = true;
				}

				if (!firstDone) {

					try {
						JsonObject stDup = joinStatusByToken.get(token);
						if (stDup == null) {
							stDup = new JsonObject().put("token", token).put("nodeId", nodeId);
						}
						stDup.put("token", token);
						stDup.put("nodeId", nodeId);
						stDup.put("total", total);
						stDup.put("success", success);
						stDup.put("fail", fail);
						stDup.put("lastTargetNodeId", lastTargetNodeId);
						stDup.put("lastStatus", lastStatus);
						stDup.put("error", error);
						stDup.put("done", true);
						stDup.put("status", "done");
						joinStatusByToken.put(token, stDup);
					} catch (Exception ignore) {
					}

					return;
				}
			}

			// Log each update for observability
			getContext().logger()
					.info("[HTTP-DISCOVERY-V2][MESH_STATUS] token=" + token + " nodeId=" + nodeId + " total=" + total
							+ " success=" + success + " fail=" + fail + " lastTargetNodeId=" + lastTargetNodeId
							+ " lastStatus=" + lastStatus + (error != null ? " error=" + error : "") + " done=" + done);

			JsonObject st = joinStatusByToken.get(token);
			if (st == null) {
				st = new JsonObject().put("token", token).put("nodeId", nodeId);
			}

			// Standard fields
			st.put("token", token);
			st.put("nodeId", nodeId);
			st.put("total", total);
			st.put("success", success);
			st.put("fail", fail);
			st.put("lastTargetNodeId", lastTargetNodeId);
			st.put("lastStatus", lastStatus);
			st.put("error", error);
			st.put("done", done);

			// High-level state used by HTTP joinStatus endpoint
			if (done) {
				st.put("status", "done");
			} else {
				st.put("status", "connecting");
			}

			if (done) {
				// Synthetic reconnect tokens (prefix "reconnect-") are not in the join queue.
				// Skip all join-completion side-effects for them — membership + socket already
				// handled in joinRequest handler on the server and via mesh on the client.
				boolean isSyntheticReconnect = token.startsWith("reconnect-");
				if (isSyntheticReconnect) {
					st.put("status", "done");
					joinStatusByToken.put(token, st);
					getContext().logger().info("[HTTP-DISCOVERY-V2][MESH_STATUS][RECONNECT] token=" + token + " nodeId="
							+ nodeId + " — reconnect mesh done (synthetic token, no queue ops)");
					// completeActiveJoin is intentionally skipped — token was never queued.
				} else {
					// Normal join: fire topologyChanged, attach join list, broadcast to peers.
					try {
						ClusterNode node = nodeId != null ? cluster().getNodes().get(nodeId) : null;
						if (node != null) {
							cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED,
									node);
						}
					} catch (Exception e) {
						getContext().logger().error(e);
					}

					try {
						st.put("result", generateJoinRequest());
					} catch (Exception e) {
						st.put("resultError", e.getMessage());
					}

					try {
						if (isActiveServer() && nodeId != null) {
							broadcastJoinToExistingNodes(nodeId);
						}
					} catch (Exception e) {
						getContext().logger().warn("[HTTP-DISCOVERY-V2] broadcastJoin failed -> " + e.getMessage());
					}

					completeActiveJoin(token, st);
				}
			} else {
				joinStatusByToken.put(token, st);
			}

		} catch (Exception e) {
			try {
				message.replyFail(e);
			} catch (Exception ignore) {
			}
			getContext().logger().error(e);
		}
	}

	/**
	 * Handles the supplied joining node ID for this HTTP discovery v2.
	 *
	 * @param joiningNodeId joining node ID for this operation
	 */
	public void broadcastJoinToExistingNodes(String joiningNodeId) {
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

				// Skip nodes that are still waiting in the join queue (pending or connecting).
				// They haven't meshed yet — when their turn comes they will receive the full
				// up-to-date member list and open their own comm sockets.
				try {
					String targetToken = tokenByNodeId.get(target.id());
					if (targetToken != null) {
						JsonObject targetStatus = joinStatusByToken.get(targetToken);
						String s = targetStatus != null ? targetStatus.getString("status") : null;
						if ("pending".equalsIgnoreCase(s) || "connecting".equalsIgnoreCase(s)) {
							getContext().logger().info("[HTTP-DISCOVERY-V2] join broadcast skipped for target="
									+ target.id() + " — token status=" + s + " (not yet meshed)");
							continue;
						}
					}
				} catch (Exception ignore) {
				}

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

	@Override
	public void processJoinRequest(AbstractInteractMessage message) {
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
	public void processLeaveRequest(AbstractInteractMessage message) {
		// no-op (to be implemented)
	}

	@Override
	public void notifyForNewNode(String nodeId) {
		// no-op (to be implemented)
	}

	@Override
	public void resetCommPort(Handler<AsyncResult<Void>> handler) {
		// no-op (to be implemented)
		handler.handle(Future.succeededFuture());
	}

	@Override
	public void reConnectToDiscovery() {
		// Reconnect path: probe discovery with reconnect hint so server can respond
		// with
		// lightweight membership (only discovery entry). This lets the node rebuild the
		// missing discovery<->node comm socket while assuming the rest of the mesh is
		// preserved.
		if (isServer()) {
			return;
		}
		connectHttpDiscoveryServerV2(true, ar -> {
			if (ar.succeeded()) {
				getContext().logger().warn("Successfully reconnected to the Discovery Server");
			} else {
				getContext().logger().error(ar.cause());
			}
		});
	}

	@Override
	public void leaveNode(Node node) {
		if (stopped) return;
		try {
			if (!(node instanceof ClusterNode)) {
				return;
			}
			ClusterNode clusterNode = (ClusterNode) node;
			if (clusterNode.id() == null || clusterNode.id().equals(getContext().id())) {
				return;
			}

			boolean isLeavingDiscoveryServer = false;
			try {
				Object v = clusterNode.getAttributes() != null
						? clusterNode.getAttributes().get("isHttpDiscoveryServer")
						: null;
				isLeavingDiscoveryServer = v instanceof Boolean b && b;
			} catch (Exception ignore) {
			}

			// Best-effort cleanup
			try {
				var sock = cluster().getCommunicationSpi().getCommClients().remove(clusterNode.id());
				if (sock != null) {
					try {
						sock.close();
					} catch (Exception ignore) {
					}
				}
			} catch (Exception ignore) {
			}

			try {
				cluster().getNodes().remove(clusterNode.id());
			} catch (Exception ignore) {
			}
			try {
				cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, clusterNode);
			} catch (Exception ignore) {
			}

			// Failover behavior: if active discovery left, reconfigure.
			if (isLeavingDiscoveryServer) {
				if (!isServer()) {
					// Client-configured nodes should reconnect to whichever discovery becomes
					// available.
					reConnectToDiscovery();
				} else {
					getContext().logger().warn("Active Discovery Server left the cluster. Node " + getContext().name()
							+ " re-configuring as discovery server");
					try {
						// Start our own HTTP discovery server on this node.
						start(ar -> {
							if (ar.succeeded()) {
								getContext().logger().warn("Node " + getContext().name()
										+ ", successfully re-configured as a Discovery Server");
							} else {
								getContext().logger().error(ar.cause());
							}
						});
					} catch (Exception e) {
						getContext().logger().error(e);
					}
				}
			}
		} catch (Exception e) {
			getContext().logger().error(e);
		}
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
	public JsonArray generateJoinRequest(boolean reconnect) throws Exception {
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
				if (n.id().equals(getContext().id())) {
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

		return new JsonObject().put("id", clusterNode.id()).put("clusterName", clusterNode.getClusterName())
				.put("cacheReplicationIdentity", clusterNode.getCacheReplicationIdentity())
				.put("nodeType", clusterNode.nodeType() != null ? clusterNode.nodeType().value : null)
				.put("addresses", clusterNode.addresses()).put("joinTime", clusterNode.getJoinTime())
				.put("comAddress", rawComAddress).put("name", clusterNode.getName())
				.put("attributes", clusterNode.getAttributes());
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
		String token = WiUUID.timeBasedUUID().toString();
		String nodeId = joinEntry != null ? joinEntry.getString("id") : null;

		JsonObject st = new JsonObject().put("status", "pending").put("token", token).put("nodeId", nodeId);
		joinStatusByToken.put(token, st);
		if (nodeId != null) {
			tokenByNodeId.put(nodeId, token);
		}

		joinTokenQueue.addLast(token);
		tryActivateNextJoin();
		return token;
	}

	/**
	 * Returns the join status.
	 *
	 * @param token token for this operation
	 * @return the join status
	 */
	public JsonObject getJoinStatus(String token) {
		return joinStatusByToken.get(token);
	}

	/**
	 * Tests whether join active is set.
	 *
	 * @param token token for this operation
	 * @return whether join active is set
	 */
	public boolean isJoinActive(String token) {
		return token != null && token.equals(activeJoinToken);
	}

}
