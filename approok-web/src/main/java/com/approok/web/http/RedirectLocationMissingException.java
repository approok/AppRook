package com.approok.web.http;

/** Indicates that a redirect response lacks the Location value needed to resolve a new request. */
public class RedirectLocationMissingException extends RuntimeException {

    /**
	 * 
	 */
	private static final long serialVersionUID = 4067517794849654899L;
	/** Numeric HTTP status code. */
	private final int statusCode;

    /**
     * Records the failure with the supplied status code.
     *
     * @param statusCode numeric HTTP status code
     */
    public RedirectLocationMissingException(int statusCode) {
        super("Redirect response (" + statusCode + ") received but 'Location' header is missing.");
        this.statusCode = statusCode;
    }

    /** {@return the numeric HTTP status code} */
    public int getStatusCode() {
        return statusCode;
    }
}
