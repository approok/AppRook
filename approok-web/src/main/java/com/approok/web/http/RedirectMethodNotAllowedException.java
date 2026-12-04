package com.approok.web.http;

import io.netty.handler.codec.http.HttpMethod;

/** Carries the HTTP method and target when the client's redirect policy refuses the next request. */
public class RedirectMethodNotAllowedException extends RuntimeException {

    /**
	 * 
	 */
	private static final long serialVersionUID = -5252058829068829930L;
	/** Method. */
	private final HttpMethod method;
    /** Target URI. */
    private final String targetUri;

    /**
     * Records the failure with the supplied method, target URI.
     *
     * @param method method for this operation
     * @param targetUri target URI
     */
    public RedirectMethodNotAllowedException(HttpMethod method, String targetUri) {
        super("Redirect not allowed for HTTP method: " + method + " to URI: " + targetUri);
        this.method = method;
        this.targetUri = targetUri;
    }

    /** {@return the method} */
    public HttpMethod getMethod() {
        return method;
    }

    /** {@return the target URI} */
    public String getTargetUri() {
        return targetUri;
    }
}
