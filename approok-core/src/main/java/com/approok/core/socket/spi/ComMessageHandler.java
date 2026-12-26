package com.approok.core.socket.spi;

import java.io.Serializable;
import java.util.Optional;

import org.apache.commons.lang3.SerializationUtils;

import com.approok.cache.CacheMessage;
import com.approok.cache.CacheMessageHandler;
import com.approok.cache.CacheSyncHolder;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.TCPDiscovery;
import com.approok.core.eventbus.EventBusComMessageHandler;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.TcpMessageCode;
import com.approok.core.type.TopologyChangeEventType;
import com.approok.core.utils.Nodes;

/** Dispatches operations received on the cluster communication channel. */
public class ComMessageHandler extends AbstractMessageHandler {

	/**
	 * Creates a communication message handler with the supplied communication spi.
	 *
	 * @param communicationSpi communication spi for this operation
	 */
	public ComMessageHandler(CommunicationSpi communicationSpi) {
		super(communicationSpi);
	}

	public Future<Boolean> handle(AbstractInteractMessage message) {

		Promise<Boolean> promise = Promise.promise();

		switch (message.getCode()) {
        case TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL:
        case TcpMessageCode.TCP_COM_SNAPSHOT_PUBLISH:
        case TcpMessageCode.TCP_COM_SNAPSHOT_AGGREGATE: {
            int responseCode = message.getCode() + 1;
            if (!getCommunicationSpi().isCurrentClusterSender(message)) {
                message.setNodeId(getContext().id()).setCode(responseCode).replyFail(
                    new com.approok.cache.snapshot.SnapshotException(com.approok.cache.snapshot.SnapshotException.Code.STALE));
                break;
            }
            getContext().caching().snapshots().receive(message, result -> {
                message.setNodeId(getContext().id()).setCode(responseCode);
                if (result.failed()) message.replyFail(result.cause());
                else if (result.succeeded()) {
                    Buffer payload = result.result();
                    try { message.replySuccess(payload); } finally { payload.release(); }
                }
            });
            break;
        }
        case TcpMessageCode.TCP_COM_SNAPSHOT_CONTROL_REPLY:
        case TcpMessageCode.TCP_COM_SNAPSHOT_PUBLISH_REPLY:
        case TcpMessageCode.TCP_COM_SNAPSHOT_AGGREGATE_REPLY: {
            if (getCommunicationSpi().isCurrentClusterSender(message)) competeQueuedRequestEntry(message);
            break;
        }
        case TcpMessageCode.TCP_COM_CACHE_PLACEMENT:
        case TcpMessageCode.TCP_COM_PARTITION_TRANSFER:
        case TcpMessageCode.TCP_COM_PARTITION_DATA: {
            int code = message.getCode();
            int reply = code + 1; // Each partition protocol has an adjacent response code.
            if (!getCommunicationSpi().isCurrentClusterSender(message)) {
                message.setNodeId(getContext().id()).setCode(reply).replyFail("Obsolete partition connection");
                break;
            }
            var caching = getContext().caching();
            var request = switch (code) {
                case TcpMessageCode.TCP_COM_CACHE_PLACEMENT -> caching.receivePartitionPlacement(message);
                case TcpMessageCode.TCP_COM_PARTITION_TRANSFER -> caching.receivePartitionTransfer(message);
                default -> caching.receivePartitionData(message);
            };
            request.onComplete(result -> {
                message.setNodeId(getContext().id()).setCode(reply);
                if (result.failed()) message.replyFail(result.cause());
                else {
                    Buffer payload = result.result();
                    try { message.replySuccess(payload); } finally { payload.release(); }
                }
            });
            break;
        }
        case TcpMessageCode.TCP_COM_CACHE_PLACEMENT_REPLY:
        case TcpMessageCode.TCP_COM_PARTITION_TRANSFER_REPLY:
        case TcpMessageCode.TCP_COM_PARTITION_DATA_REPLY: {
            if (getCommunicationSpi().isCurrentClusterSender(message)) competeQueuedRequestEntry(message);
            break;
        }
        case TcpMessageCode.TCP_COM_CACHE_AGGREGATE: {
            if (!getCommunicationSpi().isCurrentClusterSender(message)) {
                message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_CACHE_AGGREGATE_REPLY)
                        .replyFail(new com.approok.cache.query.aggregate.AggregateException(
                                com.approok.cache.query.aggregate.AggregateException.Code.STALE_TARGET));
                break;
            }
            getCacheMessageHandler().aggregate(message, result -> {
                message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_CACHE_AGGREGATE_REPLY);
                if (result.failed()) message.replyFail(result.cause());
                else if (result.succeeded()) {
                    Buffer payload = com.approok.cache.query.aggregate.AggregateProtocol.encodeResult(result.result());
                    try { message.replySuccess(payload); } finally { payload.release(); }
                }
            });
            break;
        }
        case TcpMessageCode.TCP_COM_CACHE_AGGREGATE_REPLY: {
            if (getCommunicationSpi().isCurrentClusterSender(message)) competeQueuedRequestEntry(message);
            break;
        }
        case TcpMessageCode.TCP_COM_CACHE_HANDOFF: {
            if (!getCommunicationSpi().isCurrentClusterSender(message)) {
                message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_CACHE_HANDOFF_REPLY).replyFail("Obsolete cache handoff connection");
                break;
            }
            CacheMessage<Object> request = (CacheMessage<Object>) message;
            getCacheMessageHandler().handoff(request, result -> {
                request.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_CACHE_HANDOFF_REPLY);
                if (result.failed()) request.replyFail(result.cause());
                else { request.setValue(result.result()); request.replySuccess(request.serialize()); }
            });
            break;
        }
        case TcpMessageCode.TCP_COM_CACHE_HANDOFF_REPLY: {
            if (getCommunicationSpi().isCurrentClusterSender(message)) competeQueuedRequestEntry(message);
            break;
        }
        case TcpMessageCode.TCP_CHANNEL_DOCUMENTS:
        case TcpMessageCode.TCP_HTTP_ROUTES_SUBSCRIBE:
        case TcpMessageCode.TCP_HTTP_ROUTES_UPDATE:
        case TcpMessageCode.TCP_HTTP_ROUTES_UNSUBSCRIBE: {
            getCommunicationSpi().dispatchSystemMessage(message);
            break;
        }
        case TcpMessageCode.TCP_CHANNEL_DOCUMENTS_REPLY:
        case TcpMessageCode.TCP_HTTP_ROUTES_ACK: {
            if (getCommunicationSpi().isCurrentClusterSender(message)) competeQueuedRequestEntry(message);
            break;
        }
		case TcpMessageCode.TCP_COM_REQUEST: {
			if (getContext().tcpMemoryBudget().overloaded()) {
				message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_RESPONSE)
						.replyFail(com.approok.core.socket.tcp.TcpMemoryBudget.rejection());
				break;
			}
			if (getContext().messaging().getClusterMessageReceiver() != null) {
				getContext().messaging().getClusterMessageReceiver().messageReceived(message);
			} else {
				message.setCode(TcpMessageCode.TCP_COM_RESPONSE);
				message.replyFail("Target node not have a direct TCP message receiver");
			}
			break;
		}
		case TcpMessageCode.TCP_COM_RESPONSE: {
			competeQueuedRequestEntry(message);
			break;
		}

		case TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED_OK: {
			competeQueuedRequestEntry(message);
			break;
		}

		case TcpMessageCode.TCP_COM_RECONNECT_INFO: {
			if (getCommunicationSpi().getConfig().isRequirePeerAuthentication()
					&& getContext().cluster().getDiscoverySpi() instanceof TCPDiscovery) break;
			Optional<ClusterNode> opNode = Nodes.getAllNodes(getContext()).stream()
					.filter(p -> p.id().equals(message.getPayload().toJsonObject().getString("nodeId"))).findFirst();
			if (opNode.isPresent()) {
				opNode.get().setComSocket((TCPMessageSocket) message.getSocket());
				getCommunicationSpi().getCluster().getTopologyChangeHandler()
						.topologyChanged(TopologyChangeEventType.NODE_RECONNECTED, opNode.get());
				getContext().logger().warn("Node communication socket " + " -> " + opNode.get());
			}
			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_SYNC_REQUEST: {

			getCacheMessageHandler().syncRequest(message, hndlr -> {
				if (hndlr.succeeded()) {
					message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_SYNC_RESPONSE)
							.replySuccess(SerializationUtils.serialize(hndlr.result()));
				} else {
					message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_SYNC_RESPONSE)
							.replyFail(hndlr.cause());
				}
			});
			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_SYNC_RESPONSE: {
			try {
				// If remote side marks this as FAILED, don't attempt to deserialize payload.
				if (message.getStatus() == AsyncMessageStatus.FAILED) {
					competeQueuedRequestEntry(message);
					getCacheMessageHandler().opsFail(message);
					break;
				}
				if (message.getPayload() == null || message.getPayload().getBytes() == null
						|| message.getPayload().getBytes().length == 0) {
					competeQueuedRequestEntry(message);
					break;
				}

				CacheSyncHolder caches = message.deserializePayload();
				getCacheMessageHandler().syncResponse(caches, hndlr -> {
					competeQueuedRequestEntry(message);
					getCacheMessageHandler().opsSuccess(message);
				});

			} catch (Exception e) {
				// Treat unexpected decode issues as failure for the original request.
				message.setStatus(AsyncMessageStatus.FAILED).setCause(e);
				competeQueuedRequestEntry(message);
				getCacheMessageHandler().opsFail(message);
			}
			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_CREATE: {
			getCacheMessageHandler().create(message, hndlr -> {
				if (hndlr.succeeded()) {
					message.setNodeId(getContext().getId()).setPayload(Buffer.buffer())
							.setCode(TcpMessageCode.TCP_COM_CACHE_OPS_OK).replySuccess(message.serialize());
				} else {
					message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL)
							.replyFail(hndlr.cause());
				}
			});
			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_QUERY: {
			CacheMessage<?> cacheMessage = (CacheMessage<?>) message;

			getCacheMessageHandler().query(cacheMessage, handlerQuery -> {
				if (handlerQuery.succeeded()) {
					cacheMessage.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_OK)
							.replySuccess(cacheMessage.serialize());
				} else {
					handlerQuery.cause().printStackTrace();
					message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL)
							.replyFail(handlerQuery.cause());
				}
			});

			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_PUT: {
			CacheMessage<?> cacheMessage = (CacheMessage<?>) message;
            if (cacheMessage.getReplicationStream() != null && !getCommunicationSpi().isCurrentClusterSender(message)) {
                message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL).replyFail("Obsolete replication connection");
                break;
            }
			getCacheMessageHandler().put(cacheMessage, handlerPut -> {
				if (handlerPut.succeeded()) {
					message.setNodeId(getContext().getId()).setPayload(Buffer.buffer())
							.setCode(TcpMessageCode.TCP_COM_CACHE_OPS_OK).replySuccess(message.serialize());
				} else {
					handlerPut.cause().printStackTrace();
					message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL)
							.replyFail(handlerPut.cause());
				}
			});

			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_REMOVE: {

			CacheMessage<?> cacheMessage = (CacheMessage<?>) message;
            if (cacheMessage.getReplicationStream() != null && !getCommunicationSpi().isCurrentClusterSender(message)) {
                message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL).replyFail("Obsolete replication connection");
                break;
            }

			getCacheMessageHandler().remove(cacheMessage, handlerRemove -> {
				if (handlerRemove.succeeded()) {
					message.setNodeId(getContext().getId())
							.setPayload(
									Buffer.buffer(SerializationUtils.serialize((Serializable) handlerRemove.result())))
							.setCode(TcpMessageCode.TCP_COM_CACHE_OPS_OK).replySuccess(message.serialize());
				} else {
					message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL)
							.replyFail(handlerRemove.cause());
				}

			});

			break;
		}
		case TcpMessageCode.TCP_COM_CACHE_DISPOSE: {

			CacheMessage<?> cacheMessage = (CacheMessage<?>) message;

			getCacheMessageHandler().dispose(cacheMessage.getCacheName(), handlerDispos -> {
				if (handlerDispos.succeeded()) {
					message.setNodeId(getContext().getId()).setPayload(Buffer.buffer())
							.setCode(TcpMessageCode.TCP_COM_CACHE_OPS_OK).replySuccess(message.serialize());
				} else {
					message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL)
							.replyFail(handlerDispos.cause());
				}

			});

			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_SET_PNID: {

			CacheMessage<?> cacheMessage = (CacheMessage<?>) message;
            if (cacheMessage.getLeadership() != null && !getCommunicationSpi().isCurrentClusterSender(message)) {
                message.setNodeId(getContext().id()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL).replyFail("Obsolete primary announcement connection");
                break;
            }

			getCacheMessageHandler().setPrimaryNodeId(cacheMessage,
					handlerPnid -> {
						if (handlerPnid.succeeded()) {
							message.setNodeId(getContext().getId()).setPayload(Buffer.buffer())
									.setCode(TcpMessageCode.TCP_COM_CACHE_OPS_OK).replySuccess(message.serialize());
						} else {
							message.setNodeId(getContext().getId()).setCode(TcpMessageCode.TCP_COM_CACHE_OPS_FAIL)
									.replyFail(handlerPnid.cause());
						}

					});

			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_OPS_FAIL: {
			competeQueuedRequestEntry(message);
			getCacheMessageHandler().opsFail(message);
			break;
		}

		case TcpMessageCode.TCP_COM_CACHE_OPS_OK: {
			competeQueuedRequestEntry(message);
			getCacheMessageHandler().opsSuccess(message);
			break;
		}

		case TcpMessageCode.TCP_COM_EVENT_BUS_EXPLORE_CONSUMER: {
			getContext().eventBus().hasConsumer((TCPMessage) message);
			break;
		}

		case TcpMessageCode.TCP_COM_EVENT_BUS_REGISTER_CONSUMER: {
			if (Boolean.TRUE.equals(getContext().attribute("isHttpDiscoveryServer"))) {
				getContext().cluster().getDiscoverySpi().getEventBusRegistryService()
						.registerConsumer(message.getPayload().toString(), message.getNodeId());
			}
			break;
		}

		case TcpMessageCode.TCP_COM_EVENT_BUS_UNREGISTER_CONSUMER: {
			if (Boolean.TRUE.equals(getContext().attribute("isHttpDiscoveryServer"))) {
				getContext().cluster().getDiscoverySpi().getEventBusRegistryService()
						.unregisterConsumer(message.getPayload().toString(), message.getNodeId());
			}
			break;
		}
		case TcpMessageCode.TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE: {

			try {
				ClusterNode node = getContext().cluster().getDiscoverySpi().getEventBusRegistryService()
						.selectNodes(message.getPayload().toString());

				message.setNodeId(getContext().getId())
						.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE_RESPONSE)
						.setPayload(node == null ? null : Buffer.buffer(node.id())).replySuccess(message.serialize());

			} catch (Exception e) {
				e.printStackTrace();
				message.replyFail(e);
			}

			break;
		}
		case TcpMessageCode.TCP_COM_EVENT_BUS_SELECT_CONSUMER_NODE_RESPONSE: {
			competeQueuedRequestEntry(message);
			break;
		}

		case TcpMessageCode.TCP_COM_EVENT_BUS_FOUND_CONSUMER: {
			competeQueuedRequestEntry(message);
			break;
		}
		case TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST: {
			if (getEventBusComMessageHandler() != null) {
				getEventBusComMessageHandler().messageReceived(message);
			} else {
				message.setNodeId(getContext().getId()).setPayload(Buffer.buffer())
						.setCode(TcpMessageCode.TCP_COM_CACHE_OPS_OK).replySuccess(message.serialize());
			}
			break;
		}

		case TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL: {
			competeQueuedRequestEntry(message);
			break;
		}

		case TcpMessageCode.TCP_COM_EVENT_BUS_RESPONSE: {
			competeQueuedRequestEntry(message);
			break;
		}

		case TcpMessageCode.TCP_COM_EVENT_BUS_CONSUMER_REGISTRED: {
			getContext().eventBus().getEventBusComMessageHandler().remoteConsumerRegistered((TCPMessage) message);
			break;
		}

		case TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST: {
			getContext().cluster().getDiscoverySpi().processJoinRequest(message);
			break;
		}
		
		case TcpMessageCode.TCP_CLUSTER_JOIN_REQUEST_OK: {
			competeQueuedRequestEntry(message);
			break;
		}

		case TcpMessageCode.TCP_CLUSTER_NODE_LEFT: {
			getContext().cluster().getDiscoverySpi().processLeaveRequest(message);
			break;
		}
		case TcpMessageCode.TCP_DISCOVERY_MESH_STATUS: {
			getContext().cluster().getDiscoverySpi().processMeshStatus(message);
			break;
		}
		case TcpMessageCode.TCP_DISCOVERY_MESH_STATUS_ACK: {
			competeQueuedRequestEntry(message);
			break;
		}

		}
		return promise;

	}

	private void competeQueuedRequestEntry(AbstractInteractMessage message) {
		try {
			// Atomic claim: exactly one of {response delivery, expiry sweep} may
			// win the wrapper, otherwise the request handler can be invoked twice
			// around the timeout boundary.
			var queue = getCommunicationSpi().mRequestQueue;
			ComRequestWrapper wrapper = queue.get(message.getId());
			if (wrapper != null && wrapper.accepts(message) && queue.remove(message.getId(), wrapper)) {
				wrapper.handle(message);
			}
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	private CacheMessageHandler getCacheMessageHandler() {
		return getContext().caching().getCacheMessageHandler();
	}

	private EventBusComMessageHandler getEventBusComMessageHandler() {
		return getContext().eventBus().getEventBusComMessageHandler();
	}

}
