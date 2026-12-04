package com.approok.web.http;

/** Signals that proxy routing could not find the requested resource. */
public class HttpProxyResourceNotFoundException extends Throwable {

	private static final long serialVersionUID = 6051858160553294124L;

	/** Creates a HTTP proxy resource not found exception with default field values. */
	public HttpProxyResourceNotFoundException() {
		super("Any source server could not be found!");
	}

	/**
	 * Records the failure with the supplied message.
	 *
	 * @param message message used to describe the failure
	 */
	public HttpProxyResourceNotFoundException(String message) {
		super(message);
	}

}
