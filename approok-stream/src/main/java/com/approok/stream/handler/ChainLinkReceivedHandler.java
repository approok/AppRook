package com.approok.stream.handler;

import com.approok.stream.chain.ChainLink;
import com.approok.stream.provider.OutputProvider;

/** Observes receipt of an individual link and its associated output provider. */
public interface ChainLinkReceivedHandler {

	/**
	 * Handles one incoming link.
	 * @param chainLink received stream part
	 * @param outputProvider provider for that transfer
	 */
	public void linkReceived(ChainLink chainLink,OutputProvider outputProvider);
}
