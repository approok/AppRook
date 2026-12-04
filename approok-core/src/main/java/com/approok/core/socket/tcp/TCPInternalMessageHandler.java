package com.approok.core.socket.tcp;

import com.approok.core.buffer.Buffer;

/** Contract for handling internal TCP messages. */
public interface TCPInternalMessageHandler {

	/**
	 * Handles the supplied message for this TCP internal message handler.
	 *
	 * @param message message to process
	 * @param socket socket for this operation
	 */
	public void handle(Buffer message,int socket);
}
