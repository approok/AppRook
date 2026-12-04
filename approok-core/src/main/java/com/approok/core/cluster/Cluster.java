package com.approok.core.cluster;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.cluster.discovery.Discovery;
import com.approok.core.cluster.discovery.TCPDiscovery;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.TopologyChangeHandler;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.ConnectionSide;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.TopologyChangeEventType;
import com.approok.core.utils.Nodes;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.*;
import java.util.Map.Entry;
import java.util.stream.Collectors;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Coordinates discovery and communication for one application context. Startup begins
 * the communication listener and starts discovery. Observe topology changes separately
 * when the application depends on a particular remote member being present.
 */
public class Cluster {

	/** Creates a cluster before its context and services are configured. */
	public Cluster() {
	}

	/** System consumer cluster node join. */
	public static final String SYSTEM_CONSUMER_CLUSTER_NODE_JOIN = "SYSTEM_CONSUMER_CLUSTER_NODE_JOIN-";
	/** System consumer cluster node left. */
	public static final String SYSTEM_CONSUMER_CLUSTER_NODE_LEFT = "SYSTEM_CONSUMER_CLUSTER_NODE_LEFT-";

	private Context context;
	private String name;
	private Map<String, ClusterNode> nodes;

	private Discovery discoverySpi;
	private CommunicationSpi communicationSpi;
	private ClusterConfig clusterConfig;
	private TopologyChangeHandler topologyChangeHandler;
    private final java.util.concurrent.CopyOnWriteArrayList<TopologyChangeHandler> topologyListeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    private final TopologyChangeHandler topologyDispatcher = (type, node) -> {
        Future<Void> result = Future.succeededFuture();
        try {
            if (topologyChangeHandler != null) result = topologyChangeHandler.topologyChanged(type, node);
        } finally {
            for (TopologyChangeHandler listener : topologyListeners) {
                try { listener.topologyChanged(type, node); }
                catch (RuntimeException error) { if (context != null && context.logger() != null) context.logger().error(error); }
            }
        }
        return result;
    };

    /**
     * Registers an independent observer for subsequent topology changes. Notifications call
     * it inline and disregard the observer's returned future.
     * @param listener non-null topology observer
     * @return a handle that removes the registration when closed
     */
    public AutoCloseable addTopologyListener(TopologyChangeHandler listener) {
        topologyListeners.add(Objects.requireNonNull(listener));
        return () -> topologyListeners.remove(listener);
    }
	private Handler<Throwable> onExceptionCaught;

	/**
	 * Builds the cluster and associates it with the context. Use {@link #start} to start its
	 * services.
	 * @param context owner of the cluster
	 * @param clusterConfig cluster and transport settings
	 * @return configured cluster
	 * @throws Exception if discovery or communication setup fails
	 */
	public static Cluster create(Context context, ClusterConfig clusterConfig) throws Exception {

		try {
			Cluster cluster = new Cluster();
			cluster.setName(clusterConfig.getClusterName());
			cluster.setNodes(new ConcurrentHashMap<String, ClusterNode>());
			cluster.setContext(context);
			cluster.setClusterConfig(clusterConfig);
			context.cluster(cluster);

			if (clusterConfig.getDiscoverySpiConfig().getDiscoveryType() == DiscoveryType.HTTP) {
				cluster.setDiscoverySpi(Discovery.create("com.approok.web.http.discoveryV2.HttpDiscoveryV2", context,
						clusterConfig.getDiscoverySpiConfig()));
			}

			if (clusterConfig.getDiscoverySpiConfig().getDiscoveryType() == DiscoveryType.TCP) {
				cluster.setDiscoverySpi(new TCPDiscovery(context,
						clusterConfig.getDiscoverySpiConfig()));
			}

			cluster.setCommunicationSpi(
					new CommunicationSpi(context, cluster, clusterConfig.getCommunicationSpiConfig()));

			return cluster;
		} catch (Exception e) {
			e.printStackTrace();
			throw e;
		}

	}

	private void addThisToCluster() {

		getContext().setId(getContext().getId());
		getContext().setName(getContext().getName());
		getContext().setConnectionSide(ConnectionSide.SERVER);
		getContext().setNodeType(getContext().nodeType());
		getContext().setDiscoveryAddress(getDiscoverySpi().getConfig().getLocalAddress());
		getContext().setComAddress(getCommunicationSpi().getLocalAddress());
		getContext().setJoinTime(System.nanoTime());
		getContext().setAddresses(new ArrayList<String>());
		try {
			Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();

			while (interfaces.hasMoreElements()) {
				NetworkInterface networkInterface = interfaces.nextElement();
				Enumeration<InetAddress> inetAddresses = networkInterface.getInetAddresses();
				while (inetAddresses.asIterator().hasNext()) {
					InetAddress inetAddress = (InetAddress) inetAddresses.asIterator().next();
					getContext().addresses().add(inetAddress.getHostAddress());
				}
			}

			getNodes().put(getContext().id(), getContext());
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Starts communication and discovery and reports their initialization outcome.
	 * @param handler receives the started cluster or failure
	 */
	public void start(Handler<AsyncResult<Cluster>> handler) {

		getContext().logger().info("Cluster starting -> " + this);
		getCommunicationSpi().getConfig().setReconnectAttempts(0);

		getDiscoverySpi().resetCommPort(hndlrRc -> {
			getCommunicationSpi().start(handleStartComSpi -> {

				if (handleStartComSpi.succeeded()) {
					addThisToCluster();

					setTopologyChangeHandler(new TopologyChangeHandler() {
						@Override
						public Future<Void> topologyChanged(TopologyChangeEventType eventType, ClusterNode node) {
							Cluster.this.topologyChanged(eventType, node);
							return null;
						}
					});

					getCommunicationSpi().onClientClosed(clientClosed -> {
						leaveClosedNodes(clientClosed);
					});

					context.runOnContext(runDs -> {
						getDiscoverySpi().start(handleStartDiscoverySpi -> {
							if (handleStartDiscoverySpi.succeeded()) {
								// Don't block cluster join on discovery readiness
								handler.handle(Future.succeededFuture(this));
								// NOTE: Cache synchronization is now deferred to mesh completion (HTTP V2)
							} else {
								handler.handle(Future.failedFuture(handleStartDiscoverySpi.cause()));
							}
						});

					});

				} else {
					handler.handle(Future.failedFuture(handleStartComSpi.cause()));
				}
			});
		});

	}

	/**
	 * Processes a closed communication channel and removes nodes whose matching connection has gone away.
	 *
	 * @param clientClosed communication socket that closed
	 */
	public void leaveClosedNodes(TCPMessageSocket clientClosed) {
		try {
			if (getDiscoverySpi().getConfig().getDiscoveryType() == DiscoveryType.HTTP) {

				Optional<Entry<String, AbstractNetworkSocket<AbstractInteractMessage>>> opClientSocket = getCommunicationSpi()
						.getCommClients().entrySet().stream().filter(p -> p.getValue().id().equals(clientClosed.id()))
						.findFirst();

				if (opClientSocket.isPresent()) {
					Optional<ClusterNode> opNode = Nodes.getAllNodes(getContext()).stream()
							.filter(p -> p.id().equals(opClientSocket.get().getKey())).findFirst();
					if (opNode.isPresent()) {
						getDiscoverySpi().leaveNode(opNode.get());
					}
				}

			}
		} catch (Exception e) {
			context.logger().error(e);
		}
	}

	/**
	 * Closes cache replication and stops cluster communication.
	 * @param handler receives the completion or failure of the stop operation
	 */
	public void stop(Handler<AsyncResult<Void>> handler) {
		Future<Void> closing;
		try {
			getContext().logger().info("Cluster stopping -> " + this);
			closing = getContext().caching().closeReplicationAsync();
		} catch (Exception error) {
			handler.handle(Future.failedFuture(error));
			return;
		}
		closing.onComplete(closed -> {
			if (closed.failed()) {
				handler.handle(Future.failedFuture(closed.cause()));
				return;
			}
			var discoveryStopped = Promise.<Void>promise();
			try {
				var discovery = getDiscoverySpi();
				if (discovery == null) discoveryStopped.tryComplete();
				else discovery.stop(result -> {
					if (result.succeeded()) discoveryStopped.tryComplete();
					else discoveryStopped.tryFail(result.cause());
				});
			} catch (Exception error) {
				discoveryStopped.tryFail(error);
			}
			discoveryStopped.future().onComplete(result -> {
				try {
					getCommunicationSpi().stop();
					getContext().logger().info("Cluster stopped -> " + this);
				} catch (Exception error) {
					handler.handle(Future.failedFuture(error));
					return;
				}
				handler.handle(result);
			});
		});
	}

	/**
	 * Returns the closed communication sockets.
	 *
	 * @return the closed communication sockets
	 * @throws Exception the requested closed communication sockets cannot be obtained
	 */
	public List<String> getClosedCommSockets() throws Exception {
		try {
			List<ClusterNode> nodes = Nodes.getAllNodes(context);
			List<String> leftNodes = new ArrayList<>();
			for (ClusterNode ld : nodes) {
				if (!ld.id().equals(context.id()) && ld.getComSocket().isShutdown()) {
					leftNodes.add(ld.id());
				}
			}
			return leftNodes;
		} catch (Exception e) {
			throw e;
		}

	}

	private Future<Void> topologyChanged(TopologyChangeEventType eventType, ClusterNode node) {
		// Forwarding the event to Caching
		getContext().caching().getTopologyChangeHandler().topologyChanged(eventType, node);

		switch (eventType) {
		case NODE_JOINED: {

			if (node == null || node.id() == null) {
				break;
			}

			final String nodeId = node.id();

			nodes.put(nodeId, node);

			break;
		}
		case NODE_LEFT: {
			getContext().eventBus().getEventBusComMessageHandler().nodeLeft(node);
			break;
		}
		case NODE_RECONNECTED:
			break;
		default:
			throw new IllegalArgumentException("Unexpected value: " + eventType);
		}

		System.out.println();
		getContext().logger().warn("Cluster Topology Changed -> [event=" + eventType + ", online=" + getNodes().size()
				+ ", eventNode=" + (node != null ? node.toString() : "") + "]");
		System.out.println();

		return null;
	}

	@Override
	public String toString() {
		return "[clusterName=" + getName() + "]";
	}

	/** {@return the name} */
	public String getName() {
		return name;
	}

	/**
	 * Sets the name.
	 *
	 * @param name name
	 */
	public void setName(String name) {
		this.name = name;
	}

	/**
	 * Gets the nodes
	 *
	 * @return the nodes
	 */
	public Map<String, ClusterNode> getNodes() {
		return nodes;
	}

	/**
	 * Gets the list of nodes
	 *
	 * @return the all nodes
	 */
	public List<ClusterNode> getAllNodes() {
		return nodes.entrySet().stream().collect(Collectors.mapping(Entry::getValue, Collectors.toList()));
	}

	/**
	 * Gets all nones without the local node
	 *
	 * @return the remote nodes
	 */
	public List<ClusterNode> getRemoteNodes() {
		return nodes.entrySet().stream().filter(p -> !p.getValue().id().toString().equals(getContext().getId()))
				.collect(Collectors.mapping(Entry::getValue, Collectors.toList()));
	}

	/**
	 * Get {@link ClusterNode} by the given nodeId
	 *
	 * @param nodeId node identifier
	 * @return the node by ID
	 */
	public ClusterNode getNodeById(String nodeId) {
		return nodes.get(nodeId);
	}

	/**
	 * Sets the nodes.
	 *
	 * @param nodes new nodes
	 */
	public void setNodes(Map<String, ClusterNode> nodes) {
		this.nodes = nodes;
	}

	/** {@return the discovery spi} */
	public Discovery getDiscoverySpi() {
		return discoverySpi;
	}

	/**
	 * Sets the discovery spi.
	 *
	 * @param discoverySpi new discovery spi
	 */
	public void setDiscoverySpi(Discovery discoverySpi) {
		this.discoverySpi = discoverySpi;
	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the context.
	 *
	 * @param context new context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

	/** {@return the communication spi} */
	public CommunicationSpi getCommunicationSpi() {
		return communicationSpi;
	}

	/**
	 * Sets the communication spi.
	 *
	 * @param communicationSpi new communication spi
	 */
	public void setCommunicationSpi(CommunicationSpi communicationSpi) {
		this.communicationSpi = communicationSpi;
	}

	/** {@return the cluster configuration} */
	public ClusterConfig getClusterConfig() {
		return clusterConfig;
	}

	/**
	 * Sets the cluster configuration.
	 *
	 * @param clusterConfig new cluster configuration
	 */
	public void setClusterConfig(ClusterConfig clusterConfig) {
		this.clusterConfig = clusterConfig;
	}

	/** {@return the topology dispatcher} */
	public TopologyChangeHandler getTopologyChangeHandler() {
		return topologyDispatcher;
	}

	/**
	 * Sets the topology change handler.
	 *
	 * @param topologyChangeHandler new topology change handler
	 */
	public void setTopologyChangeHandler(TopologyChangeHandler topologyChangeHandler) {
		this.topologyChangeHandler = topologyChangeHandler;
	}

	/** {@return the on exception caught} */
	public Handler<Throwable> getOnExceptionCaught() {
		return onExceptionCaught;
	}

	/**
	 * Registers the callback used to observe exceptions reported by the cluster.
	 *
	 * @param onExceptionCaught callback for reported failures
	 */
	public void onExceptionCaught(Handler<Throwable> onExceptionCaught) {
		this.onExceptionCaught = onExceptionCaught;
	}

}
