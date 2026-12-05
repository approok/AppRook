package com.approok.core.cluster.discovery;

import com.approok.core.Context;
import com.approok.core.Node;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Futures;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.ProcessLog;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.TCPConnectionException;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.type.SocketConnectionState;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import com.approok.core.utils.Nodes;
import com.approok.core.utils.UtilNetwork;
import com.approok.core.worker.QueueEntryImpl;
import com.approok.core.worker.QueueWorker;
import com.approok.core.worker.QueueWorkerExecution;

import io.netty.channel.nio.NioEventLoopGroup;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Discovers peers and manages cluster membership over TCP. */
public class TCPDiscovery extends AbstractDiscovery {

	private TCPServer mTcpServer;
	private volatile boolean stopped;
	private ScheduledFuture<?> leaveCheck;
	private Future<Void> shutdown;
	/** Discovery requests. */
	protected final ConcurrentHashMap<SocketAddress, Promise<TCPClient>> mDiscoveryRequests = new ConcurrentHashMap<>();

	/**
	 * Creates a TCP discovery with the supplied context and configuration.
	 *
	 * @param context context for this operation
	 * @param config settings to use
	 */
	public TCPDiscovery(Context context, DiscoveryConfig config) {
		super(context, config);

	}

	@Override
	public void init() {
	}

	@Override
	public synchronized void start(Handler<AsyncResult<Void>> handler) {
		if (stopped) { handler.handle(Future.failedFuture("Discovery stopped")); return; }
		getContext().logger().info("TcpDiscoverySpi started -> " + getConfig().getLocalAddress());
		startTCPServer(handlerStart -> {
			if (handlerStart.succeeded()) {
				handler.handle(Future.succeededFuture());
			} else {
				handlerStart.cause().printStackTrace();
				handler.handle(Future.failedFuture(handlerStart.cause()));
			}
		});

	}

	private void startTCPServer(Handler<AsyncResult<Void>> handler) {

		mTcpServer = new TCPServer(getContext(), getConfig().getServerConfig(),
				new NioEventLoopGroup(), TCPServer.Kind.CLUSTER_DISCOVERY);

		mTcpServer.onClientConnected(handlerClientConnected -> {

			handlerClientConnected.onExceptionCaught(hndlrExc -> {
				if (cluster().getOnExceptionCaught() != null) {
					cluster().getOnExceptionCaught()
							.handle(new TCPConnectionException(hndlrExc.getMessage(), hndlrExc, null));
				} else {
					getContext().logger()
							.error("An error occurred on the discovery connection socket -> " + hndlrExc.getMessage());
				}
			});
			handlerClientConnected.handler(this.clientMessageReceived);

		});

		mTcpServer.onClientClosed(handlerClientClosed -> {
			scheduleClosedNodeCheck();
		});

		mTcpServer.listen(handlerStart -> {
			if (handlerStart.succeeded()) {
				detectRemoteNodes(handlerDetectremoteNodes -> {
					if (stopped) {
						handler.handle(Future.failedFuture("Discovery stopped"));
					} else if (handlerDetectremoteNodes.succeeded()) {
						handler.handle(Future.succeededFuture());
					} else {
						handler.handle(Future.failedFuture(handlerDetectremoteNodes.cause()));
					}
				});
			} else {
				handler.handle(Future.failedFuture(handlerStart.cause()));
			}
		});

	}

	private void detectRemoteNodes(Handler<AsyncResult<Void>> handler) {

		try {
			List<SocketAddress> addresses = getConfig().getRemoteAddress();
            if (addresses.isEmpty()) { handler.handle(Future.succeededFuture()); return; }
			getContext().logger().info(
					"[SSL/TLS=" + getConfig().getClientConfig().isSsl() + ", clusterName=" + cluster().getName() + "]");

			AtomicInteger current = new AtomicInteger();
			current.set(0);

			ProcessLog processLog = getContext().logger().createProcess("Discovering other services", addresses.size());
			getContext().logger()
					.info("DiscoverySPI going to try to connect [" + addresses.size() + "] remote addresses..");

			QueueWorker<QueueEntryImpl> discQueueWorker = QueueWorker.create(getContext(),
					getContext().getId() + "discQueueWorker", 60, 10, 10, true);

            Runnable addressDone = () -> {
                int finished = current.incrementAndGet();
                processLog.set(finished);
                if (finished == addresses.size()) {
                    processLog.close();
                    discQueueWorker.dispose();
                    handler.handle(Future.succeededFuture());
                }
            };

			discQueueWorker.build(hnbdlrBuild -> {
				hnbdlrBuild.setOnExecute(new Handler<QueueWorkerExecution<QueueEntryImpl>>() {

					@Override
					public void handle(QueueWorkerExecution<QueueEntryImpl> event) {
						SocketAddress address = (SocketAddress) event.getQueueEntry().getVal();
						if (stopped || mTcpServer.getAddress().equals(address)) {
							event.release();
							addressDone.run();
							return;
						}
						try {
							var settings = new NetworkClientConfig(getConfig().getClientConfig());
							settings.setReconnectAttempts(0);
							discoveryRemoteServer(discoveryTcpClient(address, settings)).onComplete(result -> {
								event.release();
								addressDone.run();
							});
						} catch (RuntimeException failure) {
							getContext().logger().error(failure);
							event.release();
							addressDone.run();
						}

					}
				});

				discQueueWorker.exucute();

			});

			for (SocketAddress address : addresses) {

				if (mTcpServer.getAddress().equals(address) && address.port() == getConfig().getLocalAddress().port()) {
                    addressDone.run();
                    continue;
				}

				QueueEntryImpl entry = new QueueEntryImpl();
				entry.setVal(address);
				discQueueWorker.addQueueEntry(entry);

			}

		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}

	}

	Future<TCPClient> discoveryRemoteServer(TCPClient client) {

        Promise<TCPClient> promise = Promise.promise();
        if (stopped) {
            promise.tryFail(new IllegalStateException("Discovery stopped"));
            return promise;
        }
        SocketAddress address = client.getRemoteAddress();
        if (mDiscoveryRequests.putIfAbsent(address, promise) != null) {
            promise.tryFail(new IllegalStateException("Discovery already pending: " + address));
            return promise;
        }
        long timeout = getContext().timer(ignored -> promise.tryFail(
                new com.approok.core.socket.spi.CommTimeoutException(client.getConfig().getSocketTimeout())),
                Math.max(1L, (long) client.getConfig().getConnectTimeout() + client.getConfig().getSocketTimeout()));
        promise.onComplete(result -> {
            getContext().cancel(timeout);
            mDiscoveryRequests.remove(address, promise);
            if (result.failed()) client.close();
        });

		client.onConnected(hndlrConn -> {
			if (promise.failed()) { hndlrConn.close(); return; }
			TCPMessageSocket socket = (TCPMessageSocket) hndlrConn;
			socket.handler(hndlrMessage -> {
				receiveRemoteServerMessage(hndlrMessage).onSuccess(hadlerSuccess -> {
                    if (promise.tryComplete(client) || promise.succeeded())
                        client.getConfig().setReconnectAttempts(getConfig().getReconnectAttempts());

				}).onFailure(handlerFail -> {
                    promise.tryFail(handlerFail);
                    socket.close();
				});

			});
			socket.onExceptionCaught(sockeException -> {
                promise.tryFail(sockeException);
				getContext().logger().error(
						"An error occurred on the discovery connection socket -> " + sockeException.getMessage());
			});

			socket.onConnectionClosed(handlerCloseConnection -> {
                promise.tryFail(new java.io.IOException("Discovery connection closed before join completed"));
				scheduleClosedNodeCheck();
			});

			// Send Cluster Discovery Request
			int code = client.getConnectionState() == SocketConnectionState.CONNECTED
					? TcpMessageCode.TCP_DISCOVERY_REQUEST
					: TcpMessageCode.TCP_DISCOVERY_RECONNECT_INFO;

			JsonObject request = client.getConnectionState() == SocketConnectionState.CONNECTED
					? new JsonObject().put("clusterName", getContext().getClusterName())
					: new JsonObject().put("nodeId", getContext().id());

			TCPMessage message = new TCPMessage().setCode(code).setPayload(request.toBuffer());

			socket.writeAndFlush(message.serialize().toComBuff()).addListener(wl -> {
				if (!wl.isSuccess()) {
					promise.tryFail(wl.cause());
				} else {
					if (client.getConnectionState() == SocketConnectionState.RECONNECTED) {
						Optional<ClusterNode> opNode = cluster().getNodes().values().stream()
								.filter(p -> p.getDiscoverySocket() != null
										&& p.getDiscoveryAddress().host().equals(socket.remoteAddress().getHostString())
										&& p.getDiscoveryAddress().port() == socket.remoteAddress().getPort())
								.findFirst();
						if (opNode.isPresent()) {
							opNode.get().setDiscoverySocket(socket);
							reInitComSocket(opNode.get(), opNode.get().getComAddress(), hndlr -> {
								if (hndlr.succeeded()) {
									cluster().getTopologyChangeHandler()
											.topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, opNode.get());
								} else {
									getContext().logger().error(hndlr.cause());
								}
							});
						}
					}

				}
			});
		});

        try {
            if (stopped) promise.tryFail(new IllegalStateException("Discovery stopped"));
            else client.connect().onFailure(promise::tryFail);
        } catch (Exception error) { promise.tryFail(error); }

		return promise;

	}

	private void reInitComSocket(ClusterNode clusterNode, SocketAddress comAddress,
			Handler<AsyncResult<Void>> handler) {

		createComSocket(comAddress, hndlrCreate -> {
			try {
				if (hndlrCreate.succeeded()) {

					JsonObject request = new JsonObject().put("nodeId", getContext().id());

					TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_COM_RECONNECT_INFO)
							.setPayload(request.toBuffer());

					TCPMessageSocket replacement = hndlrCreate.result();
					if (stopped || cluster().getNodes().get(clusterNode.id()) != clusterNode) {
						replacement.close();
						handler.handle(Future.failedFuture("Discovery member left during reconnect"));
						return;
					}
					TCPMessageSocket previous = clusterNode.getComSocket();
					clusterNode.setComSocket(replacement);
					if (previous != null && previous != replacement) previous.close();
					replacement.writeAndFlush(message.serialize().toComBuff()).addListener(written -> {
						if (written.isSuccess()) handler.handle(Future.succeededFuture());
						else {
							replacement.close();
							handler.handle(Future.failedFuture(written.cause()));
						}
					});
				} else {
					handler.handle(Future.failedFuture(hndlrCreate.cause()));
				}
			} catch (Exception e) {
				handler.handle(Future.failedFuture(e));
			}

		});

	}

	Future<SocketAddress> receiveRemoteServerMessage(AbstractInteractMessage message) {
		Promise<SocketAddress> promise = Promise.promise();
		try {
			switch (message.getCode()) {
			case TcpMessageCode.TCP_DISCOVERY_RESPONE: {
				if (message.succeeded()) {
					message.setCode(TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST)
							.replySuccess(generateJoinRequest().toBuffer()).addListener(wl -> {
								if (!wl.isSuccess()) {
									promise.tryFail(wl.cause());
								}
							});
				} else {
					promise.tryFail(message.cause());
				}
				break;
			}
            case TcpMessageCode.TCP_JOIN_CLUSTER_DONE: {
                if (message.failed()) { promise.tryFail(message.cause()); break; }
				JsonObject remoteNodeDef = new JsonObject(
						(Map<String, Object>) message.getPayload().toJsonArray().get(0));

                var peer = ClusterNode.fromJson(remoteNodeDef);
                peer.setDiscoverySocket((TCPMessageSocket) message.getSocket());
                peer.setDiscoveryAddress(SocketAddress.inetSocketAddress(message.getSocket().remoteAddress()));
                joinCluster(peer, true, handlerJoin -> {
                    if (handlerJoin.failed()) { promise.tryFail(handlerJoin.cause()); return; }
					getContext().logger().info("The Join request has accepted from remote node ["
							+ message.getSocket().remoteAddress() + "] " + message.getSocket().remoteAddress());
					promise.tryComplete(SocketAddress.inetSocketAddress(message.getSocket().remoteAddress()));
				});
				break;
			}
			}
        } catch (Exception e) {
            promise.tryFail(e);
        }
        return promise;
	}

	/** Schedules cleanup after TCP peers have had a chance to reconnect. */
	public synchronized void scheduleClosedNodeCheck() {
		if (stopped || leaveCheck != null || cluster() == null) return;
		leaveCheck = discoveryClientGroup().schedule(() -> {
			synchronized (TCPDiscovery.this) { leaveCheck = null; }
			for (ClusterNode node : Nodes.getRemoteNodes(getContext())) {
				leaveNode(node);
			}
		}, Math.max(10, cluster().getClusterConfig().getConnectionLostDelay()), TimeUnit.MILLISECONDS);
	}

	@Override
	public synchronized void stop(Handler<AsyncResult<Void>> handler) {
		if (shutdown == null) {
			var stoppedDiscovery = Promise.<Void>promise();
			shutdown = stoppedDiscovery.future();
			stopped = true;
			if (leaveCheck != null) leaveCheck.cancel(false);
			var clients = stopDiscoveryClients();
			mDiscoveryRequests.values().forEach(request -> request.tryFail(new IllegalStateException("Discovery stopped")));
			var listener = Promise.<Void>promise();
			if (mTcpServer == null) listener.tryComplete();
			else {
				mTcpServer.stop();
				mTcpServer.getEventLoopGroup().terminationFuture().addListener(done -> {
					if (done.isSuccess()) listener.tryComplete();
					else listener.tryFail(done.cause());
				});
			}
			Futures.join(clients, listener.future()).onComplete(result -> {
				if (result.succeeded()) stoppedDiscovery.tryComplete();
				else stoppedDiscovery.tryFail(result.cause());
			});
		}
		shutdown.onComplete(handler);
	}

	Handler<AbstractInteractMessage> clientMessageReceived = new Handler<AbstractInteractMessage>() {
		@Override
		public void handle(AbstractInteractMessage message) {
			try {
				switch (message.getCode()) {
				case TcpMessageCode.TCP_DISCOVERY_REQUEST: {
					// TODO Debug mode
					if (message.getPayload().toJsonObject().getString("clusterName")
							.equals(getContext().getClusterName())) {
						message.setCode(TcpMessageCode.TCP_DISCOVERY_RESPONE).replySuccess("Success");
					} else {
						message.setCode(TcpMessageCode.TCP_DISCOVERY_RESPONE).replyFail("Invalid cluster name")
								.addListener(l -> {
									message.getSocket().close();
								});
					}
					break;
				}
				case TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST: {

					JsonObject remoteNodeDef = new JsonObject(
							(Map<String, Object>) message.getPayload().toJsonArray().get(0));
					var peer = ClusterNode.fromJson(remoteNodeDef);
					peer.setDiscoverySocket((TCPMessageSocket) message.getSocket());
					joinCluster(peer, true, handlerJoin -> {
						if (handlerJoin.succeeded()) {
							try {
								message.setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE)
										.replySuccess(generateJoinRequest());
							} catch (Exception e) {
								message.setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE).replyFail(e);
							}
						} else {
							message.setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE).replyFail(handlerJoin.cause());
						}
					});
					break;
				}
				case TcpMessageCode.TCP_DISCOVERY_RECONNECT_INFO: {
					Optional<ClusterNode> opNode = Nodes.getAllNodes(getContext()).stream()
							.filter(p -> p.id().equals(message.getPayload().toJsonObject().getString("nodeId")))
							.findFirst();
					if (opNode.isPresent()) {
						getContext().logger().warn("Node reconnected -> " + opNode.get());
						opNode.get().setDiscoverySocket((TCPMessageSocket) message.getSocket());
					}
					break;
				}
				default:
					throw new IllegalArgumentException("Unexpected value: " + message.toString());
				}
			} catch (Exception e) {
				e.printStackTrace();
			}
		}
	};

	@Override
	public JsonArray generateJoinRequest() throws Exception {
		try {

			JsonArray result = new JsonArray();

			JsonObject nodeDef = generateJoinRequest(getContext());
			result.add(nodeDef);

			return result;

		} catch (Exception e) {
			throw e;
		}
	}

	private JsonObject generateJoinRequest(ClusterNode clusterNode) throws Exception {
		try {
			SocketAddress rawComAddress = clusterNode.getComAddress();

			if (rawComAddress.host().contains("/")) {
				rawComAddress = SocketAddress.inetSocketAddress(rawComAddress.port(),
						UtilNetwork.availableIpAddressFromSubnet(rawComAddress.host()).getHostName());
			}
			JsonObject nodeDef = new JsonObject().put("id", clusterNode.id())
					.put("clusterName", clusterNode.getClusterName())
					.put("cacheReplicationIdentity", clusterNode.getCacheReplicationIdentity())
					.put("nodeType", clusterNode.nodeType().value)
					.put("addresses", clusterNode.addresses())
					.put("joinTime", clusterNode.getJoinTime())
					.put("comAddress", rawComAddress)
					.put("name", clusterNode.getName())
					.put("attributes", clusterNode.getAttributes());
			return nodeDef;
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	@Override
	public void leaveNode(Node node) {
		if (stopped || !(node instanceof ClusterNode peer)) return;
		var connection = peer.getComSocket();
		if (connection != null && connection.isActive()) return;
		if (cluster().getNodes().remove(peer.id(), peer)) {
			var discoverySocket = peer.getDiscoverySocket();
			if (discoverySocket != null) discoverySocket.close();
			if (connection != null) cluster().getCommunicationSpi().getCommClients().remove(peer.id(), connection);
			cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, peer);
		}
	}

	@Override
	public void joinCluster(ClusterNode node, boolean createCommSocket, Handler<AsyncResult<ClusterNode>> handler) {
		createComSocket(node.getComAddress(), handlerCreateComSocket -> {
			if (handlerCreateComSocket.succeeded()) {
				TCPMessageSocket connection = handlerCreateComSocket.result();
				TCPMessageSocket discoveryConnection = node.getDiscoverySocket();
				if (stopped || !connection.isActive() || discoveryConnection != null && !discoveryConnection.isActive()) {
					connection.close();
					handler.handle(Future.failedFuture("Discovery connection closed during join"));
					return;
				}
				node.setComSocket(connection);
				ClusterNode old = cluster().getNodes().put(node.id(), node);
				if (old != null && old.getComSocket() != null && old.getComSocket() != connection)
					old.getComSocket().close();
				cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, node);
				getContext().logger().info("Node [" + node + "] successfully joined to the cluster. ");
				handler.handle(Future.succeededFuture(node));

			} else {
				handler.handle(Future.failedFuture(handlerCreateComSocket.cause()));
			}
		});

	}

	@Override
	public void processJoinRequest(AbstractInteractMessage message) {

	}

	@Override
	public void processLeaveRequest(AbstractInteractMessage message) {

	}

	@Override
	public EventBusRegistryService getEventBusRegistryService() {
		return null;
	}

	@Override
	public void notifyForNewNode(String nodeId) {

	}

	@Override
	public void reConnectToDiscovery() {

	}

	@Override
	public void resetCommPort(Handler<AsyncResult<Void>> handler) {
		handler.handle(Future.succeededFuture());

	}

}
