package com.approok.web.http;

import java.net.URI;

/** Indicates that following a redirect would downgrade an HTTPS request to HTTP. */
public class InsecureRedirectException extends RuntimeException {


	private static final long serialVersionUID = -3339844547325381432L;
	/** Original request URI. */
	private final URI fromUri;
    /** Redirect destination URI. */
    private final URI toUri;

    /**
     * Records the failure with the supplied from URI, to URI.
     *
     * @param fromUri original request URI
     * @param toUri redirect destination URI
     */
    public InsecureRedirectException(URI fromUri, URI toUri) {
        super("Insecure redirect detected: " + fromUri + " → " + toUri + " (HTTPS → HTTP downgrade)");
        this.fromUri = fromUri;
        this.toUri = toUri;
    }

    /** {@return the original request URI} */
    public URI getFromUri() {
        return fromUri;
    }

    /** {@return the redirect destination URI} */
    public URI getToUri() {
        return toUri;
    }
}
