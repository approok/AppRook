package com.approok.core.message;

/**
 * Runtime Exception implementation for {@link TCPMessage} reply operation
 * 
 * @author muharrem ugurelli
 *
 */
public class InteracMessageException extends RuntimeException {


	private static final long serialVersionUID = -7513369060054751038L;

	/**
	 * Records the failure with the supplied message.
	 *
	 * @param message message used to describe the failure
	 */
	public InteracMessageException(String message) {
		super(message);
	}

	/**
	 * Records the failure with the supplied message, cause.
	 *
	 * @param message message used to describe the failure
	 * @param cause underlying failure
	 */
	public InteracMessageException(String message, Throwable cause) {
		super(message, cause);
	}

	/** Creates an interac message exception with default field values. */
	public InteracMessageException() {
		super("This message has been terminated, cannot be reply");
	}
}
