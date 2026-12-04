package com.approok.web.http.discoveryV2;

import com.approok.web.http.HttpRequest;

/** Failure reported when the client does not receive a response before the configured deadline. */
public class HttpClientResponseTimeoutException extends Throwable {

	private static final long serialVersionUID = 1L;

	/**
	 * Records the failure with the supplied timeout.
	 *
	 * @param timeout timeout in milliseconds
	 */
	public HttpClientResponseTimeoutException(long timeout) {
		super("Timeout -> Http/s request could not be completed within the set timeout(" + timeout + "ms) period");
	}
	
	/**
	 * Records the failure with the supplied timeout, request.
	 *
	 * @param timeout timeout in milliseconds
	 * @param request request for this operation
	 */
	public HttpClientResponseTimeoutException(long timeout,HttpRequest request) {
		super("Timeout -> Http/s request could not be completed within the set timeout(" + timeout + "ms) period. Request -> "+request.toString());
	}

}
