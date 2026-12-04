package com.approok.core.socket.spi;

import com.approok.core.Context;

/** Base implementation for dispatching cluster communication messages. */
public abstract class AbstractMessageHandler implements MessageHandler {

	private final CommunicationSpi communicationSpi;

	/**
	 * Creates a message handler with the supplied communication spi.
	 *
	 * @param communicationSpi communication spi for this operation
	 */
	public AbstractMessageHandler(CommunicationSpi communicationSpi) {
		this.communicationSpi = communicationSpi;
	}

	/** {@return the communication spi} */
	public CommunicationSpi getCommunicationSpi() {
		return communicationSpi;
	}

	/** {@return the context} */
	public Context getContext() {
		return getCommunicationSpi().getContext();
	}

}
