package com.approok.web.http;

/** Indicates that the HTTP client's limit for followed redirects was reached. */
public class RedirectLoopException extends RuntimeException {

    /**
	 * 
	 */
	private static final long serialVersionUID = -6959080235515015862L;
	/** Maximum redirects. */
	private final int maxRedirects;

    /**
     * Records the failure with the supplied maximum redirects.
     *
     * @param maxRedirects maximum redirects for this operation
     */
    public RedirectLoopException(int maxRedirects) {
        super("Maximum redirect limit exceeded: " + maxRedirects);
        this.maxRedirects = maxRedirects;
    }

    /** {@return the maximum redirects} */
    public int getMaxRedirects() {
        return maxRedirects;
    }
}
