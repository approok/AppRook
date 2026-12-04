package com.approok.core.cluster;

import com.approok.core.Context;
import com.approok.core.async.FailedFuture;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.ClusterMessageReceiver;
import com.approok.core.socket.Messaging;
import com.approok.core.socket.NetworkSocket;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.type.TcpMessageCode;

import java.util.Optional;

/**
 * This is the helper {@link Messaging} implementations helps to
 * {@link NetworkSocket} based messaging between the clustered nodes
 * 
 * @author Muharrem Ugurelli
 *
 */
public class ClusterMessaging implements Messaging {

	private Cluster cluster;
	private ClusterMessageReceiver clusterMessageReceiver;

	/**
	 * Creates a cluster messaging with the supplied cluster.
	 *
	 * @param cluster cluster for this operation
	 */
	public ClusterMessaging(Cluster cluster) {
		this.cluster = cluster;
	}

	/**
	 * Sends a cluster message and waits asynchronously for its reply.
	 *
	 * @param targerNode destination cluster node
	 * @param message message to send
	 * @param timeout reply timeout in milliseconds
	 * @return future for the transport reply
	 */
	public Future<AbstractInteractMessage> send(ClusterNode targerNode, AbstractInteractMessage message, int timeout) {
		Promise<AbstractInteractMessage> promise = Promise.promise();
        try {
            getCommunicationSpi().send(targerNode, message, timeout, reply -> {
                try {
                    if (reply.failed()) promise.tryFail(reply.cause());
                    else if (reply.succeeded()) promise.tryComplete((AbstractInteractMessage) reply.copy());
                } catch (Exception error) { promise.tryFail(error); }
            });
        } catch (Exception error) { promise.tryFail(error); }

		return promise;
	}

	@Override
	public Future<AbstractInteractMessage> send(ClusterNode targerNode, TCPMessage message) {
		return send(targerNode, message, getCommunicationSpi().getConfig().getMessageResponseTimeout());
	}

	@Override
	public Future<AbstractInteractMessage> send(ClusterNode targerNode, Buffer payload) {

		TCPMessage message = new TCPMessage(payload);
		message.setSocket(targerNode.getComSocket()).setPayload(payload).setCode(TcpMessageCode.TCP_COM_REQUEST);
		return send(targerNode, message);

	}

	/**
	 * Sends a binary payload to the cluster node with the supplied identifier.
	 *
	 * @param targetNodeId destination node identifier
	 * @param payload payload for this operation
	 * @return future for the reply or lookup failure
	 */
	public Future<AbstractInteractMessage> sendByNodeId(String targetNodeId, Buffer payload) {
		Optional<ClusterNode> targetNode = getCluster().getNodes().values().stream()
				.filter(p -> p.id().toString().equals(targetNodeId)).findAny();
		if (targetNode.isPresent()) {
			return send(targetNode.get(), payload);
		} else {
			return new FailedFuture<>("TargetNodeNotFound");
		}
	}

	/**
	 * Sends a binary payload to the cluster node with the supplied name.
	 *
	 * @param targetNodeName target node name for this operation
	 * @param payload payload for this operation
	 * @return future for the reply or lookup failure
	 */
	public Future<AbstractInteractMessage> sendByNodeName(String targetNodeName, Buffer payload) {
		Optional<ClusterNode> targetNode = getCluster().getNodes().values().stream()
				.filter(p -> p.getName().toString().equals(targetNodeName)).findAny();
		if (targetNode.isPresent()) {
			return send(targetNode.get(), payload);
		} else {

			return new FailedFuture<>("TargetNodeNotFound");
		}
	}

	/**
	 * {@return the cluster that owns this messaging service}
	 */
	public Cluster getCluster() {
		return cluster;
	}

	@Override
	public CommunicationSpi getCommunicationSpi() {
		return getCluster().getCommunicationSpi();
	}

	@Override
	public Context getContext() {
		return getCluster().getContext();
	}

	/** {@return the cluster message receiver} */
	public ClusterMessageReceiver getClusterMessageReceiver() {
		return clusterMessageReceiver;
	}

	/**
	 * Sets the cluster message receiver.
	 *
	 * @param clusterMessageReceiver new cluster message receiver
	 */
	public void setClusterMessageReceiver(ClusterMessageReceiver clusterMessageReceiver) {
		this.clusterMessageReceiver = clusterMessageReceiver;
	}

}
