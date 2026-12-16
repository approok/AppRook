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
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.SocketConnectionState;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import com.approok.core.utils.Nodes;
import com.approok.core.utils.UtilNetwork;
import com.approok.core.worker.QueueEntryImpl;
import com.approok.core.worker.QueueWorker;
import com.approok.core.worker.QueueWorkerExecution;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.ssl.SslHandler;

import javax.net.ssl.SSLPeerUnverifiedException;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Discovers peers and manages cluster membership over TCP. */
public class TCPDiscovery extends AbstractDiscovery implements Discovery.JoinSocketTracker {

	private record LocalIdentity(String clusterId, String member) {}

	private record TransportIdentity(String localMember, String remoteMember) {}

	private volatile LocalIdentity localIdentity;
	private volatile TcpMemberChannels secureChannels;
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
	public boolean isActiveServer() {
		return secureChannels != null && !stopped;
	}

	@Override
	public boolean trackPendingJoinSocket(String nodeId, TCPMessageSocket socket) {
		var channels = secureChannels;
		if (channels == null) return false;
		try {
			var identity = transportIdentity(socket);
			return identity != null && channels.acceptIncoming(identity.remoteMember(), nodeId, socket);
		} catch (SSLPeerUnverifiedException rejected) {
			return false;
		}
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
			try {
				transportIdentity(handlerClientConnected);
			} catch (SSLPeerUnverifiedException rejected) {
				handlerClientConnected.close();
				return;
			}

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
							if (settings.isSsl()) settings.setHostnameVerification(true);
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

		Handler<TCPMessageSocket> connected = socket -> {
			if (stopped || promise.failed()) { client.close(); return; }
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

			var reconnect = socket.connectionClosed();
			socket.onConnectionClosed(closed -> {
                promise.tryFail(new java.io.IOException("Discovery connection closed before join completed"));
				if (stopped) {
					client.close();
					return;
				}
				scheduleClosedNodeCheck();
				if (promise.succeeded() && reconnect != null) reconnect.handle(closed);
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
					if (code == TcpMessageCode.TCP_DISCOVERY_RECONNECT_INFO) {
						var member = reconnectingPeer(socket);
						if (member != null) {
							if (!replaceDiscoverySocket(member, socket)) {
								client.close();
								return;
							}
							reInitComSocket(member, member.getComAddress(), hndlr -> {
								if (hndlr.succeeded()) {
									cluster().getTopologyChangeHandler()
											.topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, member);
								} else {
									getContext().logger().error(hndlr.cause());
								}
							});
						} else if (secureChannels != null) {
							client.close();
						}
					}

				}
			});
		};
		client.onConnected(socket -> {
			var tls = socket.pipeline().get(SslHandler.class);
			if (tls == null) {
				completeDiscoveryTransport(client, socket, promise, connected);
				return;
			}
			if (!"HTTPS".equals(tls.engine().getSSLParameters().getEndpointIdentificationAlgorithm())) {
				promise.tryFail("TCP Discovery requires TLS endpoint verification");
				client.close();
				return;
			}
			tls.handshakeFuture().addListener(handshake -> {
				if (handshake.isSuccess()) completeDiscoveryTransport(client, socket, promise, connected);
				else {
					promise.tryFail(handshake.cause());
					client.close();
				}
			});
		});

        try {
            if (stopped) promise.tryFail(new IllegalStateException("Discovery stopped"));
            else client.connect().onFailure(promise::tryFail);
        } catch (Exception error) { promise.tryFail(error); }

		return promise;

	}

	private void completeDiscoveryTransport(TCPClient client, TCPMessageSocket socket, Promise<TCPClient> promise,
			Handler<TCPMessageSocket> connected) {
		try {
			transportIdentity(socket);
			connected.handle(socket);
		} catch (SSLPeerUnverifiedException rejected) {
			promise.tryFail(rejected);
			client.close();
		}
	}

	private TransportIdentity transportIdentity(TCPMessageSocket socket) throws SSLPeerUnverifiedException {
		var tls = socket.pipeline().get(SslHandler.class);
		if (tls == null) {
			var local = socket.localAddress();
			var remote = socket.remoteAddress();
			if (localIdentity != null || getConfig().getServerConfig().isSsl() || local == null || remote == null
					|| !local.getAddress().isLoopbackAddress() || !remote.getAddress().isLoopbackAddress()) {
				throw new SSLPeerUnverifiedException("TCP cluster plaintext requires two loopback endpoints");
			}
			return null;
		}
		if (!tls.handshakeFuture().isSuccess()) {
			throw new SSLPeerUnverifiedException("TCP cluster TLS handshake has not completed");
		}
		var expected = localIdentity;
		if (expected == null) throw new SSLPeerUnverifiedException("TCP cluster TLS identity was not selected before startup");
		var session = tls.engine().getSession();
		var local = TcpClusterCertificates.member(session.getLocalCertificates(), expected.clusterId());
		var remote = TcpClusterCertificates.member(session.getPeerCertificates(), expected.clusterId());
		if (!expected.member().equals(local)) throw new SSLPeerUnverifiedException("TCP cluster local member identity changed");
		if (local.equals(remote)) throw new SSLPeerUnverifiedException("TCP cluster peer has the local member identity");
		return new TransportIdentity(local, remote);
	}

	private ClusterNode reconnectingPeer(TCPMessageSocket socket) {
		var channels = secureChannels;
		if (channels != null) {
			try {
				return channels.member(transportIdentity(socket).remoteMember());
			} catch (SSLPeerUnverifiedException rejected) {
				return null;
			}
		}
		return cluster().getNodes().values().stream()
				.filter(peer -> peer.getDiscoverySocket() != null && peer.getDiscoveryAddress() != null
						&& peer.getDiscoveryAddress().host().equals(socket.remoteAddress().getHostString())
						&& peer.getDiscoveryAddress().port() == socket.remoteAddress().getPort())
				.findFirst().orElse(null);
	}

	private boolean replaceDiscoverySocket(ClusterNode member, TCPMessageSocket replacement) {
		var channels = secureChannels;
		if (channels == null) {
			member.setDiscoverySocket(replacement);
			return true;
		}
		try {
			var identity = transportIdentity(replacement);
			return identity != null && channels.replaceDiscovery(identity.remoteMember(), member, replacement);
		} catch (SSLPeerUnverifiedException rejected) {
			return false;
		}
	}

	private void reInitComSocket(ClusterNode clusterNode, SocketAddress comAddress,
			Handler<AsyncResult<Void>> handler) {
		if (stopped) {
			handler.handle(Future.failedFuture("Discovery stopped"));
			return;
		}
		var discovery = clusterNode.getDiscoverySocket();
		var previous = clusterNode.getComSocket();
		if (secureChannels != null && previous != null && previous.isActive()) {
			handler.handle(Future.succeededFuture());
			return;
		}
		openMemberSocket(clusterNode, comAddress, hndlrCreate -> {
			try {
				if (hndlrCreate.succeeded()) {
					TCPMessageSocket replacement = hndlrCreate.result();
					var channels = secureChannels;
					if (channels != null) {
						if (installReconnectedMemberSocket(channels, clusterNode, discovery, previous, replacement)) {
							if (previous != null) previous.close();
							handler.handle(Future.succeededFuture());
						} else {
							replacement.close();
							handler.handle(Future.failedFuture("TCP member admission changed during reconnect"));
						}
						return;
					}

					JsonObject request = new JsonObject().put("nodeId", getContext().id());

					TCPMessage message = new TCPMessage().setCode(TcpMessageCode.TCP_COM_RECONNECT_INFO)
							.setPayload(request.toBuffer());

					if (stopped || cluster().getNodes().get(clusterNode.id()) != clusterNode) {
						replacement.close();
						handler.handle(Future.failedFuture("Discovery member left during reconnect"));
						return;
					}
					TCPMessageSocket oldSocket = clusterNode.getComSocket();
					clusterNode.setComSocket(replacement);
					if (oldSocket != null && oldSocket != replacement) oldSocket.close();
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

	private boolean installReconnectedMemberSocket(TcpMemberChannels channels, ClusterNode member,
			TCPMessageSocket discovery, TCPMessageSocket previous, TCPMessageSocket replacement) {
		try {
			return channels.replaceOutgoing(transportIdentity(replacement).remoteMember(), member,
					discovery, previous, replacement);
		} catch (SSLPeerUnverifiedException rejected) {
			return false;
		}
	}

	private void openMemberSocket(ClusterNode member, SocketAddress address,
			Handler<AsyncResult<TCPMessageSocket>> handler) {
		createComSocket(address, connected -> {
			if (connected.failed()) {
				handler.handle(connected);
				return;
			}
			var socket = connected.result();
			var ready = Promise.<TCPMessageSocket>promise();
			ready.onComplete(handler);
			try {
				var discovery = member.getDiscoverySocket();
				if (discovery == null || !Objects.equals(transportIdentity(discovery), transportIdentity(socket))) {
					throw new SSLPeerUnverifiedException("Node TCP and TCP Discovery member identities differ");
				}
				var request = new TCPMessage().setCode(TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED)
						.setNodeId(getContext().id());
				var messages = socket.handler();
				var timeout = socket.eventLoop().schedule(() -> ready.tryFail("Node TCP socket setup timed out"),
						getConfig().getMessageResponseTimeout(), TimeUnit.MILLISECONDS);
				ChannelFutureListener closed = ignored -> ready.tryFail(new IOException("Node TCP socket closed during setup"));
				ready.onComplete(result -> {
					timeout.cancel(false);
					socket.closeFuture().removeListener(closed);
					if (result.failed()) socket.close();
				});
				socket.handler(response -> {
					if (response.getCode() != TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED_OK
							|| !request.getId().equals(response.getId()) || !member.id().equals(response.getNodeId())
							|| stopped || !socket.isActive()) {
						ready.tryFail("Unexpected Node TCP socket setup acknowledgement");
						return;
					}
					socket.handler(messages);
					ready.tryComplete(socket);
				});
				socket.closeFuture().addListener(closed);
				if (!ready.isComplated()) socket.writeAndFlush(request.serialize().toComBuff()).addListener(written -> {
					if (!written.isSuccess()) ready.tryFail(written.cause());
				});
			} catch (SSLPeerUnverifiedException | RuntimeException failure) {
				socket.close();
				ready.tryFail(failure);
			}
		});
	}

	Future<SocketAddress> receiveRemoteServerMessage(AbstractInteractMessage message) {
		Promise<SocketAddress> promise = Promise.promise();
		try {
			switch (message.getCode()) {
			case TcpMessageCode.TCP_DISCOVERY_RESPONE: {
				if (message.succeeded()) {
					var channels = secureChannels;
					if (channels != null) {
						var discovery = (TCPMessageSocket) message.getSocket();
						channels.expect(transportIdentity(discovery).remoteMember(), discovery, null);
					}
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
			if (secureChannels != null) secureChannels.stop();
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
					if (secureChannels != null) {
						joinCluster(peer, () -> message.setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE)
								.replyAndTerminate(AsyncMessageStatus.SUCCEEDED, generateJoinRequest().toBuffer(), null),
								result -> {
									if (result.failed()) replyJoinFailure(message, result.cause());
								});
						break;
					}
					joinCluster(peer, true, handlerJoin -> {
						if (handlerJoin.succeeded()) {
							try {
									message.setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE)
										.replySuccess(generateJoinRequest()).addListener(written -> {
											if (!written.isSuccess()) discardUnconfirmedMember(peer);
										});
							} catch (Exception e) {
									discardUnconfirmedMember(peer);
									message.getSocket().close();
							}
						} else {
								message.setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE).replyFail(handlerJoin.cause())
										.addListener(written -> message.getSocket().close());
						}
					});
					break;
				}
				case TcpMessageCode.TCP_DISCOVERY_RECONNECT_INFO: {
					Optional<ClusterNode> opNode = Nodes.getAllNodes(getContext()).stream()
							.filter(p -> p.id().equals(message.getPayload().toJsonObject().getString("nodeId")))
							.findFirst();
					if (opNode.isPresent()) {
						if (replaceDiscoverySocket(opNode.get(), (TCPMessageSocket) message.getSocket())) {
							getContext().logger().warn("Node reconnected -> " + opNode.get());
						} else {
							message.getSocket().close();
						}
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
		var channels = secureChannels;
		if (channels != null) {
			if (!channels.removeDisconnected(peer)) return;
		} else {
			var connection = peer.getComSocket();
			if (connection != null && connection.isActive() || !cluster().getNodes().remove(peer.id(), peer)) return;
			if (connection != null) cluster().getCommunicationSpi().getCommClients().remove(peer.id(), connection);
		}
		var discoverySocket = peer.getDiscoverySocket();
		if (discoverySocket != null) discoverySocket.close();
		cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_LEFT, peer);
	}

	@Override
	public void joinCluster(ClusterNode node, boolean createCommSocket, Handler<AsyncResult<ClusterNode>> handler) {
		joinCluster(node, null, handler);
	}

	private void joinCluster(ClusterNode node, TcpMemberChannels.JoinConfirmation confirmation,
			Handler<AsyncResult<ClusterNode>> handler) {
		var channels = secureChannels;
		TcpMemberChannels.Admission admission = null;
		if (channels != null) {
			try {
				var discovery = node.getDiscoverySocket();
				if (discovery == null || node.id() == null || node.id().isBlank()) {
					throw new SSLPeerUnverifiedException("TCP cluster join requires a member on a verified Discovery session");
				}
				admission = channels.expect(transportIdentity(discovery).remoteMember(), discovery, node.id());
			} catch (SSLPeerUnverifiedException rejected) {
				handler.handle(Future.failedFuture(rejected));
				return;
			}
		}
		var pending = admission;
		openMemberSocket(node, node.getComAddress(), handlerCreateComSocket -> {
			if (handlerCreateComSocket.succeeded()) {
				TCPMessageSocket connection = handlerCreateComSocket.result();
				TCPMessageSocket discoveryConnection = node.getDiscoverySocket();
				if (stopped || !connection.isActive() || discoveryConnection != null && !discoveryConnection.isActive()) {
					connection.close();
					if (pending != null) channels.abort(pending);
					handler.handle(Future.failedFuture("Discovery connection closed during join"));
					return;
				}
				if (pending != null) {
					channels.confirm(pending, node, connection, confirmation).onComplete(result -> {
						if (result.succeeded()) memberJoined(node, handler);
						else handler.handle(Future.failedFuture(result.cause()));
					});
					return;
				}
				node.setComSocket(connection);
				ClusterNode old = cluster().getNodes().put(node.id(), node);
				if (old != null && old.getComSocket() != null && old.getComSocket() != connection)
					old.getComSocket().close();
				memberJoined(node, handler);

			} else {
				if (pending != null) channels.abort(pending);
				handler.handle(Future.failedFuture(handlerCreateComSocket.cause()));
			}
		});

	}

	private void memberJoined(ClusterNode node, Handler<AsyncResult<ClusterNode>> handler) {
		cluster().getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, node);
		getContext().logger().info("Node [" + node + "] successfully joined to the cluster. ");
		handler.handle(Future.succeededFuture(node));
	}

	private void replyJoinFailure(AbstractInteractMessage message, Throwable cause) {
		if (message.isTerminated() || !message.getSocket().isActive()) {
			message.getSocket().close();
			return;
		}
		message.setCode(TcpMessageCode.TCP_JOIN_CLUSTER_DONE).replyFail(cause)
				.addListener(written -> message.getSocket().close());
	}

	private void discardUnconfirmedMember(ClusterNode member) {
		var connection = member.getComSocket();
		if (connection != null) connection.close().addListener(closed -> leaveNode(member));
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
		if (getConfig().getServerConfig().isSsl()) {
			try {
				var node = cluster().getCommunicationSpi().getConfig();
				String clusterId = cluster().getClusterConfig().getClusterId();
				var stores = List.of(node.getServerConfig().getKeyStoreConfig(), node.getClientConfig().getKeyStoreConfig(),
						getConfig().getServerConfig().getKeyStoreConfig(), getConfig().getClientConfig().getKeyStoreConfig());
				String identity = TcpClusterCertificates.member(stores.getFirst(), clusterId);
				for (var store : stores.subList(1, stores.size())) {
					if (!identity.equals(TcpClusterCertificates.member(store, clusterId))) {
						throw new SSLPeerUnverifiedException("Node TCP and TCP Discovery require the same local member identity");
					}
				}
				localIdentity = new LocalIdentity(clusterId, identity);
				secureChannels = new TcpMemberChannels(cluster());
			} catch (Exception invalid) {
				handler.handle(Future.failedFuture(new IllegalArgumentException("Cannot select the TCP cluster TLS identity", invalid)));
				return;
			}
		}
		handler.handle(Future.succeededFuture());

	}

}
