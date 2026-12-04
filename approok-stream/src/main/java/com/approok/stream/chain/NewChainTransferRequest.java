package com.approok.stream.chain;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;

/**
 * Carries an incoming chain, its first link and a callback to acknowledge preparation.
 * Use the chain identifier when configuring an output target.
 */
public class NewChainTransferRequest {

	private final ChainLink chainLink;
	private final Chain chain;
	private final Handler<AsyncResult<Void>> onComplate;
	
	
	/**
	 * Creates a new chain transfer request with the supplied chain, chain link and handler.
	 *
	 * @param chain chain for this operation
	 * @param chainLink chain link for this operation
	 * @param handler callback that receives the completion outcome
	 */
	public NewChainTransferRequest(Chain chain,ChainLink chainLink,Handler<AsyncResult<Void>> handler) {
		this.chain=chain;
		this.chainLink = chainLink;
		this.onComplate=handler;
	}

	/**
	 * Creates a new chain transfer request from the supplied input.
	 *
	 * @param chain chain for this operation
	 * @param chainLink chain link for this operation
	 * @param handler callback that receives the completion outcome
	 * @return the resulting new chain transfer request
	 */
	public static NewChainTransferRequest create(Chain chain,ChainLink chainLink,Handler<AsyncResult<Void>> handler) {
		return new NewChainTransferRequest(chain,chainLink,handler);

	}
 
	/** {@return the chain} */
	public Chain getChain() {
		return chain;
	}

	/** {@return the callback used to report whether the receiver is ready} */
	public Handler<AsyncResult<Void>> onComplate() {
		return onComplate;
	}

	/** {@return the chain link} */
	public ChainLink getChainLink() {
		return chainLink;
	}


}
