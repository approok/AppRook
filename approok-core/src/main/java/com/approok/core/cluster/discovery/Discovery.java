package com.approok.core.cluster.discovery;

import com.approok.core.async.Future;
import com.approok.core.Context;
import com.approok.core.Node;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPMessageSocket;

import java.lang.reflect.InvocationTargetException;

/**
 * Finds cluster peers and maintains the registry used to locate remote event bus consumers. Extend
 * {@link AbstractDiscovery} to add another discovery transport. Follow the initialization, start,
 * and shutdown lifecycle so the cluster can observe readiness and leave cleanly.
 */
public interface Discovery {

	/** One authenticated admission on one live Node TCP connection. */
	record MemberConnection(String localUri, String peerUri, String peerId, long generation, TCPMessageSocket socket) {}

	/**
	 * Returns the current authenticated member binding for the exact socket, or null
	 * when discovery cannot attest it. The caller must recheck it before each use.
	 */
	default MemberConnection currentMemberConnection(String peerId, TCPMessageSocket socket) {
		return null;
	}

	/**
	 * Constructs a discovery implementation with the supplied context and settings.
	 * The legacy class names for built-in TCP and HTTP discovery remain
	 * valid configuration values.
	 *
	 * @param className the binary name of the discovery implementation
	 * @param context the context for this service
	 * @param config the discovery settings
	 * @return the constructed discovery service
	 * @throws ClassNotFoundException if the implementation class cannot be loaded
	 * @throws NoSuchMethodException if the public discovery constructor is missing
	 * @throws InstantiationException if the implementation is abstract
	 * @throws IllegalAccessException if access to the constructor is denied
	 * @throws InvocationTargetException if the constructor throws
	 */
	public static Discovery create(String className, Context context, DiscoveryConfig config)
			throws InstantiationException, IllegalAccessException, IllegalArgumentException, InvocationTargetException,
			NoSuchMethodException, SecurityException, ClassNotFoundException {
		if ("com.wilabs.core.cluster.discovery.TCPDiscovery".equals(className)) {
			className = TCPDiscovery.class.getName();
		} else if ("com.wilabs.web.http.discoveryV2.HttpDiscoveryV2".equals(className)) {
			className = "com.approok.web.http.discoveryV2.HttpDiscoveryV2";
		}
		Class<?> clazz = Class.forName(className);
		Discovery discoverySPI = (Discovery) clazz.getConstructor(Context.class, DiscoveryConfig.class)
				.newInstance(context, config);
		return discoverySPI;

	}

	/** Initializes this discovery for use. */
	void init();

	/**
	 * Starts the implementation's discovery service.
	 * @param handler receives the startup outcome
	 */
	void start(Handler<AsyncResult<Void>> handler);

	/**
	 * Releases listeners owned by discovery before cluster communication stops.
	 *
	 * @param handler the callback to invoke for this operation
	 */
	default void stop(Handler<AsyncResult<Void>> handler) {
		handler.handle(Future.succeededFuture());
	}

	/**
	 * Opens a communication socket to the supplied member address.
	 * @param comAddress advertised destination
	 * @param handler receives the connected socket or failure
	 */
	void createComSocket(SocketAddress comAddress, Handler<AsyncResult<TCPMessageSocket>> handler);

	/**
	 * Builds the payload used to announce this node to discovery.
	 *
	 * @return join request data
	 * @throws Exception the operation reports an error
	 */
	JsonArray generateJoinRequest() throws Exception;

	/**
	 * Handles departure of the supplied node.
	 *
	 * @param node cluster node targeted by this operation
	 */
	void leaveNode(Node node);

	/** Optional support for coordinators that validate a mesh report before owning a join socket. */
	interface JoinSocketTracker {
		/** {@return whether this instance is the active Discovery coordinator} */
		boolean isActiveServer();

		/**
		 * Tracks a socket awaiting the first mesh status.
		 * @param nodeId peer identified by the communication handshake
		 * @param socket channel to track while the join is in progress
		 * @return whether this channel can proceed to the mesh status exchange
		 */
		boolean trackPendingJoinSocket(String nodeId, TCPMessageSocket socket);

		/** Reserves a non-coordinator socket for a member announced by authenticated Discovery. */
		default boolean trackDirectJoinSocket(String nodeId, TCPMessageSocket socket) {
			return false;
		}
	}

	/** {@return the configuration} */
	DiscoveryConfig getConfig();

	/** {@return the event bus registry service} */
	EventBusRegistryService getEventBusRegistryService();

	/** {@return the context} */
	Context getContext();

	/**
	 * Coordinates joining through a chosen cluster member.
	 * @param node member through which to join
	 * @param createCommSocket whether to create a communication socket during the join
	 * @param handler receives the resulting member or failure
	 */
	void joinCluster(ClusterNode node, boolean createCommSocket, Handler<AsyncResult<ClusterNode>> handler);

	/**
	 * Processes an inbound discovery membership request.
	 *
	 * @param message message to process
	 */
	void processJoinRequest(AbstractInteractMessage message);

	/**
	 * Processes an inbound notice that a node is leaving the cluster.
	 *
	 * @param message message to process
	 */
	void processLeaveRequest(AbstractInteractMessage message);

	/**
	 * Announces a newly observed node to the rest of the discovery service.
	 *
	 * @param nodeId node identifier
	 */
	void notifyForNewNode(String nodeId);

	/**
	 * Refreshes the published communication port and reports the outcome.
	 *
	 * @param handler callback that receives the completion outcome
	 */
	void resetCommPort(Handler<AsyncResult<Void>> handler);

	/** Retries the connection to the discovery service. */
	void reConnectToDiscovery();

	/**
	 * Processes a reported change to communication mesh readiness.
	 *
	 * @param message message to process
	 */
	void processMeshStatus(AbstractInteractMessage message);

}
