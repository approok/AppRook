package com.approok.core.socket;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.socket.spi.CommunicationSpi;


/**
 * Sends cluster messages over a TCP-based transport. A custom implementation supplies the node
 * connection and message dispatch operations used by the cluster.
 *
 * @author Muharrem Ugurelli
 */
public interface Messaging {

	/**
	 * Sends the given message to the target and add a listener for the async
	 * response from the target node
	 *
	 * @param targerNode cluster node targeted by this operation
	 * @param payload payload for this operation
	 * @return {@link Future<Void>}
	 */
	public Future<AbstractInteractMessage> send(ClusterNode targerNode, Buffer payload);

	/**
	 * Sends the given message to the target and wait for the async response from
	 * the target node
	 *
	 * @param targerNode cluster node targeted by this operation
	 * @param message the TCP message to send
	 * @return {@link Future<Void>}
	 */
	public Future<AbstractInteractMessage> send(ClusterNode targerNode, TCPMessage message);

	/**
	 * Get the current {@link Cluster}
	 *
	 * @return the cluster
	 */
	public Cluster getCluster();

	/**
	 * Get current {@link CommunicationSpi} of the cluster
	 *
	 * @return the communication spi
	 */
	public CommunicationSpi getCommunicationSpi();

	/**
	 * Get the current context
	 *
	 * @return the context
	 */
	public Context getContext();

}
