package com.approok.core.eventbus;

import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;

/** Callback for handling events delivered by the cluster communication layer. */
public interface EventBusComMessageHandler {

	/**
	 * Dispatches an incoming event bus message from cluster transport.
	 *
	 * @param message message to process
	 */
	public void messageReceived(AbstractInteractMessage message);
	
	/**
	 * Updates event bus state after a cluster peer leaves.
	 *
	 * @param node cluster node targeted by this operation
	 */
	public void nodeLeft(ClusterNode node);
	
	/**
	 * Handles the announcement of a peer's topic registration.
	 *
	 * @param message message to process
	 */
	public void remoteConsumerRegistered(AbstractInteractMessage message);
	
}
