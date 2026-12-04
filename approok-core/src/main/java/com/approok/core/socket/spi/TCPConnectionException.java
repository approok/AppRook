package com.approok.core.socket.spi;

import com.approok.core.socket.tcp.TCPMessageSocket;

/** Carries a failure from the TCP cluster transport. */
public class TCPConnectionException extends Throwable {

	private static final long serialVersionUID = -7513369060054751038L;
	/** The socket which is on excepted */
	protected final TCPMessageSocket socket;

	/**
	 * Records the failure with the supplied message, socket.
	 *
	 * @param message message used to describe the failure
	 * @param socket socket for this operation
	 */
	public TCPConnectionException(String message, TCPMessageSocket socket) {
		super(message);
		this.socket = socket;
	}

	/**
	 * Records the failure with the supplied message, cause, socket.
	 *
	 * @param message message used to describe the failure
	 * @param cause underlying failure
	 * @param socket socket for this operation
	 */
	public TCPConnectionException(String message, Throwable cause, TCPMessageSocket socket) {
		super(message, cause);
		this.socket = socket;
	}

	/**
	 * Records the failure with the supplied socket.
	 *
	 * @param socket socket for this operation
	 */
	public TCPConnectionException(TCPMessageSocket socket) {
		super("This message has been terminated, cannot be reply");
		this.socket = socket;
	}

	/**
	 * Get the socket which is on excepted
	 *
	 * @return the socket
	 */
	public TCPMessageSocket getSocket() {
		
		return socket;
	}

}
