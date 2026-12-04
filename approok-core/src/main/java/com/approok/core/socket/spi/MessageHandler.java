package com.approok.core.socket.spi;

import com.approok.core.async.Future;
import com.approok.core.message.AbstractInteractMessage;

/** Handles an incoming cluster interaction message and reports dispatch asynchronously. */
public interface MessageHandler {

	/**
	 * Processes one incoming envelope.
	 * @param message received message with its transport metadata
	 * @return asynchronous handling outcome
	 */
	public Future<Boolean> handle(AbstractInteractMessage message);
}
