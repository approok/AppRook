package com.approok.core.socket.spi;

/** Indicates that a cluster communication request exceeded its timeout. */
public class CommTimeoutException extends Throwable {

	private static final long serialVersionUID = 1L;

	/**
	 * Records the failure with the supplied timeout.
	 *
	 * @param timeout timeout in milliseconds
	 */
	public CommTimeoutException(long timeout) {
		super("Timeout -> Message communication could not be completed within the set timeout("+timeout+"ms) period" );
	}
	
	/**
	 * Records the failure with the supplied communication request wrapper.
	 *
	 * @param comRequestWrapper communication request wrapper for this operation
	 */
	public CommTimeoutException(ComRequestWrapper comRequestWrapper) {
		super("Timeout -> Message communication could not be completed for '"+comRequestWrapper.getTopic()+"' message within the set timeout("+comRequestWrapper.getTimeout()+"ms) period");
	}

}
