package com.approok.stream.handler;

import com.approok.core.async.Handler;
import com.approok.stream.chain.ChainLink;

/**
 * Application hook for processing a received file and reporting completion.
 * @author muharrem ugurelli
 */
public interface FileReceivedHandler {

	/**
	 * Sets the chain link.
	 *
	 * @param chainLink new chain link
	 */
	public void setChainLink(ChainLink chainLink);

	/** {@return the chain link} */
	public ChainLink getChainLink();

	/**
	 * Handles the supplied handler for this file received handler.
	 *
	 * @param handler callback for the operation result
	 */
	public void fileReceived(Handler<Void> handler);

}
