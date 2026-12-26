package com.approok.core.socket.spi;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.AbstractDiscovery;
import com.approok.core.cluster.discovery.Discovery.JoinSocketTracker;
import com.approok.core.cluster.discovery.TCPDiscovery;
import com.approok.core.eventbus.SessionRoute;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.type.TcpMessageCode;

import io.netty.channel.ChannelFuture;

/** Sends cluster messages and tracks their request and reply lifecycle. */
public class CommunicationSpi {

	private final Cluster cluster;
	private final Context context;
	private CommunicationSpiConfig config;
	private ConcurrentHashMap<String, AbstractNetworkSocket<AbstractInteractMessage>> commClients;
	/** TCP server. */
	protected TCPServer mTcpServer;
	/** Communication message handler. */
	protected final ComMessageHandler mComMessageHandler;
	/** Request queue. */
	protected Map<String, ComRequestWrapper> mRequestQueue = new ConcurrentHashMap<String, ComRequestWrapper>();
	/** Request queue processer running. */
	protected AtomicBoolean mRequestQueueProcesserRunning = new AtomicBoolean(false);
	/** Client closed. */
	protected volatile Handler<TCPMessageSocket> clientClosed;
    private long requestExpiryTimer = -1;
    private Future<Void> shutdown;
    private volatile boolean stopping;
    private final Map<Integer, Handler<AbstractInteractMessage>> systemHandlers = new ConcurrentHashMap<>();

    /**
     * Scoped protocol extension. Closing an old owner cannot unregister its replacement.
     *
     * @param code extensible system request code
     * @param handler callback for messages of this code
     * @return registration handle that removes just this registration when closed
     */
    public AutoCloseable registerSystemHandler(int code, Handler<AbstractInteractMessage> handler) {
        if (code != TcpMessageCode.TCP_CHANNEL_DOCUMENTS &&
                (code < TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE || code > TcpMessageCode.TCP_HTTP_ROUTES_UNSUBSCRIBE))
            throw new IllegalArgumentException("Not an extensible system request code");
        if (systemHandlers.putIfAbsent(code, java.util.Objects.requireNonNull(handler)) != null)
            throw new IllegalStateException("System handler already registered: " + code);
        return () -> systemHandlers.remove(code, handler);
    }

    /**
     * Checks whether an inbound message came through the socket associated with the current cluster member.
     *
     * @param message message to process
     * @return whether the message came from a currently registered member's connection
     */
    public boolean isCurrentClusterSender(AbstractInteractMessage message) {
        ClusterNode sender = message.getNodeId() == null ? null : cluster.getNodes().get(message.getNodeId());
        return sender != null && message.getSocket() != null && message.getSocket().isActive()
                && (sender.getComSocket() == message.getSocket() || usesTcpMemberAdmission()
                        && getCommClients().get(sender.id()) == message.getSocket());
    }

    private boolean usesTcpMemberAdmission() {
        return getConfig().isRequirePeerAuthentication() && cluster.getDiscoverySpi() instanceof TCPDiscovery;
    }

    static boolean admitNodeSocket(TCPDiscovery discovery, int messageCode, String nodeId, TCPMessageSocket socket) {
        if (messageCode == TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED
                && discovery.trackPendingJoinSocket(nodeId, socket)) {
            return true;
        }
        socket.close();
        return false;
    }

    private ChannelFuture acknowledgeNodeSocket(AbstractInteractMessage message) {
        message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED_OK)
                .setPayload(Buffer.buffer(""));
        return message.getSocket().writeAndFlush(message.serialize().toComBuff());
    }

    /**
     * Validates the current sender and dispatches the request to its registered protocol handler.
     *
     * @param message message to process
     */
    public void dispatchSystemMessage(AbstractInteractMessage message) {
        if (!isCurrentClusterSender(message)) return; // Never trust the serialized sender id alone.
        Handler<AbstractInteractMessage> handler = systemHandlers.get(message.getCode());
        if (handler == null) {
            int reply = message.getCode() == TcpMessageCode.TCP_CHANNEL_DOCUMENTS
                    ? TcpMessageCode.TCP_CHANNEL_DOCUMENTS_REPLY : TcpMessageCode.TCP_HTTP_ROUTES_ACK;
            message.setNodeId(context.id()).setCode(reply)
                    .replySuccess(new com.approok.core.json.JsonObject().put("unavailable", true));
        } else handler.handle(message);
    }

    /**
     * Forget only this request's callback; late responses are harmless.
     *
     * @param id identifier
     */
    public void cancelRequest(String id) { mRequestQueue.remove(id); }

	/**
	 * Create a CommunicationSpi
	 *
	 * @param cluster cluster for this operation
	 * @param config settings to use
	 * @param context context for this operation
	 */
	public CommunicationSpi(Context context, Cluster cluster, CommunicationSpiConfig config) {
		this.cluster = cluster;
		this.context = context;
		this.mComMessageHandler = new ComMessageHandler(this);
		this.commClients = new ConcurrentHashMap<String, AbstractNetworkSocket<AbstractInteractMessage>>();
		this.setConfig(config);

	}

	/**
	 * Start the communication spi
	 *
	 * @param handler callback that receives the completion outcome
	 */
	public void start(Handler<AsyncResult<Void>> handler) {
		getContext().logger().info("CommunicationSpi starting..");

		doStart(handlerProvider -> {
			if (handlerProvider.succeeded()) {
				getContext().logger().info("CommunicationSpi started -> " + getConfig().getLocalAddress());
				handler.handle(Future.succeededFuture());
			} else {
				handlerProvider.cause().printStackTrace();
				handler.handle(Future.failedFuture(handlerProvider.cause()));
			}
		});

	}

	private void doStart(Handler<AsyncResult<Void>> handler) {

		try {

			getConfig().validatePeerAuthentication();
			mTcpServer = TCPServer.clusterCommunication(context, getConfig().getServerConfig(),
					getConfig().getAllowedSerializedTypes());
			if (!getConfig().isRequirePeerAuthentication()) {
				getContext().logger().warn("Cluster TCP without mutual TLS is restricted to development loopback.");
			}

			mTcpServer.onClientConnected(handlerClientConnected -> {
				if (stopping || cluster.getDiscoverySpi() instanceof AbstractDiscovery discovery
						&& !discovery.acceptsNodeSocket(handlerClientConnected)) {
					handlerClientConnected.close();
					return;
				}
				try {
					handlerClientConnected.onExceptionCaught(hndlrExc -> {
						if (getCluster().getOnExceptionCaught() != null) {
							getCluster().getOnExceptionCaught()
									.handle(new TCPConnectionException(hndlrExc.getMessage(), hndlrExc, null));
						} else {
							getContext().logger().error("An error occurred on the communication connection socket -> "
									+ hndlrExc.getMessage());
						}
					});

					handlerClientConnected.handler(discMessage -> {
						try {
							
							String senderId = discMessage.getNodeId();
							if (usesTcpMemberAdmission()) {
								var discovery = (TCPDiscovery) cluster.getDiscoverySpi();
								if (!admitNodeSocket(discovery, discMessage.getCode(), senderId, handlerClientConnected)) {
									return;
								}
								acknowledgeNodeSocket(discMessage).addListener(written -> {
									if (!written.isSuccess()) handlerClientConnected.close();
								});
								return;
							}
							var tracker = cluster.getDiscoverySpi() instanceof JoinSocketTracker candidate
									&& candidate.isActiveServer() ? candidate : null;
							if (tracker == null && getConfig().isRequirePeerAuthentication()
									&& cluster.getDiscoverySpi() instanceof JoinSocketTracker participant) {
								if (discMessage.getCode() != TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED
										|| !participant.trackDirectJoinSocket(senderId, handlerClientConnected)) {
									handlerClientConnected.close();
									return;
								}
								acknowledgeNodeSocket(discMessage).addListener(written -> {
									if (!written.isSuccess()) handlerClientConnected.close();
								});
								return;
							}
							if (discMessage.getCode() == TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED) {
								if (tracker != null) {
									if (!tracker.trackPendingJoinSocket(senderId, handlerClientConnected)) {
										handlerClientConnected.close();
										return;
									}
									// HTTP Discovery associates this channel only after accepting its mesh token.
									handlerClientConnected.observeClusterPeer(senderId);
								} else {
									getCommClients().put(senderId, handlerClientConnected);
									var peer = cluster.getNodes().get(senderId);
									if (peer != null) peer.setComSocket(handlerClientConnected);
								}
							} else if (tracker != null) {
								handlerClientConnected.close();
								return;
							}

							if (tracker != null) {
								handlerClientConnected.handler(message -> {
									if (message.getCode() == TcpMessageCode.TCP_DISCOVERY_MESH_STATUS) {
										mComMessageHandler.handle(message);
									}
								});
							} else {
								handlerClientConnected.handler(mComMessageHandler::handle);
							}
							acknowledgeNodeSocket(discMessage).addListener(written -> {
								if (!written.isSuccess()) {
									handlerClientConnected.close();
									return;
								}
								if (tracker != null) return;
								Optional.ofNullable(cluster.getNodes().get(senderId))
										.filter(node -> node.getComSocket() == handlerClientConnected && handlerClientConnected.isActive())
										.ifPresent(node -> cluster.getTopologyChangeHandler().topologyChanged(
												com.approok.core.type.TopologyChangeEventType.NODE_RECONNECTED, node));
							});

						} catch (Exception e) {
							handler.handle(Future.failedFuture(e));
						}

					});

				} catch (Exception e) {
					handler.handle(Future.failedFuture(e));
				}

			});

			mTcpServer.onClientClosed(handlerClientClosed -> {
				if (getCluster().getOnExceptionCaught() != null) {
					getCluster().getOnExceptionCaught().handle(new TCPConnectionException(
							"Communication socket connection was closed", handlerClientClosed));
				} else {
					getContext().logger().error(
							"Communication socket connection was closed -> " + handlerClientClosed.remoteAddress());
				}

				notifyClientClosed(handlerClientClosed);
			});

			mTcpServer.listen(handlerStart -> {
				if (handlerStart.succeeded()) {
					startRequestQueueWrapperProcesser();
					getContext().setComAddress(getLocalAddress());
					handler.handle(Future.succeededFuture());
				} else {
					handler.handle(Future.failedFuture(handlerStart.cause()));
				}
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

    private void startRequestQueueWrapperProcesser() {
        requestExpiryTimer = getContext().periodic(ignored -> expireRequests(), 100, 100);
    }

    void expireRequests() {
        if (!mRequestQueueProcesserRunning.compareAndSet(false, true)) return;
        try {
            for (Entry<String, ComRequestWrapper> request : mRequestQueue.entrySet()) {
                ComRequestWrapper expired = request.getValue();
                if (expired.hasExpired() && mRequestQueue.remove(request.getKey(), expired))
                    expired.handle(new TCPMessage(new CommTimeoutException(expired)));
            }
        } finally { mRequestQueueProcesserRunning.set(false); }
    }

	/** Starts shutdown of the cluster communication listener. */
	public void stop() {
		stopAsync().onFailure(failure -> context.logger().error(failure));
	}

	/** Stops the listener, its clients, and pending request processing. */
	public synchronized Future<Void> stopAsync() {
		if (shutdown != null) return shutdown;
		var stopped = Promise.<Void>promise();
		shutdown = stopped.future();
		stopping = true;
		if (requestExpiryTimer >= 0) context.cancel(requestExpiryTimer);
		if (mTcpServer != null) mTcpServer.stop();
		getCommClients().values().forEach(socket -> socket.close());
		getCommClients().clear();
		getCluster().getNodes().values().forEach(node -> {
			if (node.getDiscoverySocket() != null) node.getDiscoverySocket().close();
			if (node.getComSocket() != null) node.getComSocket().close();
		});
		getCluster().getNodes().clear();
		for (var entry : mRequestQueue.entrySet()) {
			if (mRequestQueue.remove(entry.getKey(), entry.getValue())) {
				entry.getValue().handle(new TCPMessage(new IllegalStateException("Cluster communication stopped")));
			}
		}
		if (mTcpServer == null) stopped.tryComplete();
		else mTcpServer.getEventLoopGroup().terminationFuture().addListener(done -> {
			if (done.isSuccess()) stopped.tryComplete();
			else stopped.tryFail(done.cause());
		});
		return shutdown;
	}

	/**
	 * Registers an existing request-tracking entry under its correlation identifier.
	 *
	 * @param id outbound request identifier
	 * @param handler request-tracking entry to retain
	 */
	public void addHandlerToRequestQueue(String id, ComRequestWrapper handler) {
		mRequestQueue.put(id, handler);
	}

	/**
	 * Tracks a request so its reply or timeout can be delivered to the callback.
	 *
	 * @param id outbound request identifier
	 * @param topic topic associated with the request
	 * @param timeout reply timeout in milliseconds
	 * @param handler callback for the eventual reply
	 */
	public void addHandlerToRequestQueue(String id, String topic, int timeout,
			Handler<AbstractInteractMessage> handler) {
		addHandlerToRequestQueue(id, new ComRequestWrapper(id, topic, handler, timeout));
	}

	/** {@return the communication message handler} */
	public ComMessageHandler getMessageReceiveHandler() {
		return mComMessageHandler;
	}

	/**
	 * Sends a request to the target's communication socket. With a callback, correlates
	 * its reply by message ID and reports send failures or timeouts as failed messages.
	 * @param targetNode destination member
	 * @param message envelope to send, with a distinct ID for an outstanding request
	 * @param timeout reply timeout in milliseconds
	 * @param handler reply callback, or null for a one-way write
	 * @return Netty write future, or null if submission fails synchronously
	 */
	public ChannelFuture send(ClusterNode targetNode, AbstractInteractMessage message, int timeout,
			Handler<AbstractInteractMessage> handler) {
		return send(targetNode, message, timeout, handler, null);
	}

	/** A bound session request cannot reconnect or fall back to an alternate transport. */
	public ChannelFuture send(ClusterNode targetNode, AbstractInteractMessage message, int timeout,
			Handler<AbstractInteractMessage> handler, SessionRoute route) {
        ComRequestWrapper request = handler == null ? null : new ComRequestWrapper(
                message == null ? null : message.getId(),
                message == null ? "" : String.valueOf(message.getCode()), handler, timeout, route);
        boolean registered = false;
        try {
            if (stopping) throw new IllegalStateException("Cluster communication stopped");
            if (targetNode == null) throw new NullPointerException("targetNode is null");
            if (message == null) throw new NullPointerException("message is null");
            message.setNodeId(context.id());
            var socket = targetNode.getComSocket();
            if (socket == null && route == null) {
                AbstractNetworkSocket<AbstractInteractMessage> fallback = getCommClients().get(targetNode.id());
                if (fallback instanceof TCPMessageSocket available && !available.isShutdown()) {
                    socket = available;
                    targetNode.setComSocket(available);
                    cluster.getTopologyChangeHandler().topologyChanged(
                            com.approok.core.type.TopologyChangeEventType.NODE_RECONNECTED, targetNode);
                }
            }
            if (socket == null)
                throw new IllegalStateException("No comSocket for target node id=" + targetNode.id());
            message.setSocket(socket);
            if (request != null) {
                if (mRequestQueue.putIfAbsent(message.getId(), request) != null)
                    throw new IllegalStateException("Request already pending: " + message.getId());
                registered = true;
                if (stopping) throw new IllegalStateException("Cluster communication stopped");
            }
            ChannelFuture write = route == null ? socket.writeAndFlush(message.serialize().toComBuff())
                    : route.write(targetNode, message);
            write.addListener(result -> {
                if (!result.isSuccess() && request != null && mRequestQueue.remove(request.getId(), request))
                    request.handle(new TCPMessage(result.cause()));
            });
            return write;
        } catch (Exception error) {
            if (request != null && (!registered || mRequestQueue.remove(request.getId(), request)))
                request.handle(new TCPMessage(error));
            return null;
        }
    }

	/**
	 * Sends a cluster message with the configured response timeout.
	 *
	 * @param targetNode the node that receives the message
	 * @param message the message to send
	 * @param handler the callback for the response
	 */
	public void send(ClusterNode targetNode, AbstractInteractMessage message,
			Handler<AbstractInteractMessage> handler) {
		send(targetNode, message, getConfig().getMessageResponseTimeout(), handler);

	}

	/**
	 * Publish a message to all remote nodes
	 *
	 * @param message message to process
	 */
	public void publish(AbstractInteractMessage message) {
		try {
			message.setNodeId(getContext().id());
			for (ClusterNode node : getCluster().getRemoteNodes()) {
				message.setSocket(node.getComSocket());
				if (message.getSocket() == null) {
					continue;
				}
				message.getSocket().writeAndFlush(message.serialize().toComBuff());
			}

		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Get the {@link Cluster}
	 *
	 * @return the cluster
	 */
	public Cluster getCluster() {
		return cluster;
	}

	/**
	 * Get the configuration
	 * 
	 * @return {@link CommunicationSpiConfig}
	 */
	public CommunicationSpiConfig getConfig() {
		return config;
	}

	/**
	 * Set the configuration
	 * 
	 * @param config as a {@link CommunicationSpiConfig}
	 */
	public void setConfig(CommunicationSpiConfig config) {
		this.config = config;
	}

	/**
	 * Get the {@link Context}
	 *
	 * @return the context
	 */
	public Context getContext() {
		return cluster.getContext();
	}

	/** {@return the local address} */
	public SocketAddress getLocalAddress() {
		return mTcpServer.getAddress();
	}

	/**
	 * Notifies the communication observer and processes membership for a closed channel.
	 * @param socket the incoming or outgoing communication socket that closed
	 */
	public void notifyClientClosed(TCPMessageSocket socket) {
		try {
			var observer = onClientClosed();
			if (observer != null) observer.handle(socket);
		} finally {
			if (cluster.getDiscoverySpi() != null) cluster.leaveClosedNodes(socket);
		}
	}

	/** {@return the client closed} */
	public Handler<TCPMessageSocket> onClientClosed() {
		return clientClosed;
	}

	/**
	 * Sets the client closed.
	 *
	 * @param clientClosed callback for the client closed event
	 */
	public void onClientClosed(Handler<TCPMessageSocket> clientClosed) {
		this.clientClosed = clientClosed;
	}

	/** {@return the communication clients} */
	public ConcurrentHashMap<String, AbstractNetworkSocket<AbstractInteractMessage>> getCommClients() {
		return commClients;
	}

	/**
	 * Sets the communication clients.
	 *
	 * @param commClients new communication clients
	 */
	public void setCommClients(ConcurrentHashMap<String, AbstractNetworkSocket<AbstractInteractMessage>> commClients) {
		this.commClients = commClients;
	}

}
