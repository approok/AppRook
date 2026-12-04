package com.approok.web.http;

/** Proxy routing signal used when the request addresses the gateway's own root. */
public class HttpProxyRootException extends Throwable {

	private static final long serialVersionUID = 6051858160553294124L;

	/** Creates a HTTP proxy root exception with default field values. */
	public HttpProxyRootException() {
		super("Request has not sub target!");
	}
	
	
	/**
	 * Records the failure with the supplied message.
	 *
	 * @param message message used to describe the failure
	 */
	public HttpProxyRootException(String message) {
		super(message);
	}

	

}
