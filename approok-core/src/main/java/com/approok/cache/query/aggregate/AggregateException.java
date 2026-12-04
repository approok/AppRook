package com.approok.cache.query.aggregate;

/**
 * Reports a validation, routing or evaluation failure for a scalar count. Use
 * {@link #getCode()} for handling. The message carries the failure code.
 */
public final class AggregateException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /** Classifies aggregation failures for callers and remote replies. */
    public enum Code {
        /** Invalid request. */
        INVALID_REQUEST, /** Unsupported version. */ UNSUPPORTED_VERSION, /** Scan limit. */ SCAN_LIMIT, /** Distinct limit. */ DISTINCT_LIMIT, /** Distinct bytes limit. */ DISTINCT_BYTES_LIMIT,
        /** Deadline exceeded. */
        DEADLINE_EXCEEDED, /** Interrupted. */ INTERRUPTED, /** Busy. */ BUSY, /** Not store. */ NOT_STORE, /** No target. */ NO_TARGET, /** Stale target. */ STALE_TARGET, /** Invalid response. */ INVALID_RESPONSE
    }
    /** Code. */
    private final Code code;
    /**
     * Creates a failure carrying a protocol error classification.
     * @param code error classification
     */
    public AggregateException(Code code) { super("Cache aggregate: " + code); this.code = code; }
    /** {@return the classification to use for handling the failure} */
    public Code getCode() { return code; }
}
