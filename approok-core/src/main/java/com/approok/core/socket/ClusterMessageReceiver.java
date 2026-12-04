package com.approok.core.socket;

import com.approok.core.message.AbstractInteractMessage;

/** Endpoint for dispatching messages received from the cluster. */
public interface ClusterMessageReceiver {

	/**
	 * Handles the supplied message for this cluster message receiver.
	 *
	 * @param message message to process
	 */
	public void messageReceived(AbstractInteractMessage message);
}
