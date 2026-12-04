package com.approok.web.http;

import java.util.Set;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Routing failure carrying the HTTP status to send downstream and the allowed methods for a
 * method-mismatch response.
 */
public final class HttpProxyRoutingException extends RuntimeException {
    /** Status. */
    private final HttpResponseStatus status;
    /** Allowed methods. */
    private final Set<String> allowedMethods;

    /**
     * Creates a routing error without method details.
     *
     * @param status status to send downstream
     */
    public HttpProxyRoutingException(HttpResponseStatus status) { this(status, Set.of()); }
    /**
     * Creates a routing error with the allowed methods for the request path.
     *
     * @param status status to send downstream
     * @param allowedMethods allowed method names for the matched path
     */
    public HttpProxyRoutingException(HttpResponseStatus status, Set<String> allowedMethods) {
        super(status.reasonPhrase());
        this.status = status;
        this.allowedMethods = Set.copyOf(allowedMethods);
    }
    /** {@return the status} */
    public HttpResponseStatus status() { return status; }
    /** {@return the allowed methods} */
    public Set<String> allowedMethods() { return allowedMethods; }
}
