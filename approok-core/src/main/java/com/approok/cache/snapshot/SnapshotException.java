package com.approok.cache.snapshot;

/** Closed diagnostics: never include private rows, predicates or scope values. */
public final class SnapshotException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    /** Classifies snapshot failures reported by local and remote operations. */
    public enum Code { /** Disabled. */ DISABLED, /** Closed. */ CLOSED, /** Invalid request. */ INVALID_REQUEST, /** Unsupported version. */ UNSUPPORTED_VERSION, /** Invalid response. */ INVALID_RESPONSE,
        /** No target. */
        NO_TARGET, /** Stale. */ STALE, /** Not ready. */ NOT_READY, /** Capacity. */ CAPACITY, /** Busy. */ BUSY, /** Deadline exceeded. */ DEADLINE_EXCEEDED }
    /** Code. */
    private final Code code;
    /**
     * Records the failure with the supplied code.
     *
     * @param code code for this operation
     */
    public SnapshotException(Code code) { super("Cache snapshot: " + code); this.code = code; }
    /** {@return the code} */
    public Code getCode() { return code; }
}
