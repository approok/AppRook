package com.approok.core.async;

/**
 * A future initialized with a failure and available for immediate observation.
 *
 * @param <T> the value type
 */
public final class FailedFuture<T> extends FutureImpl<T> {

    /**
     * Creates a result whose failure is immediately available to listeners.
     * @param cause failure reason, or null to use a default cause
     */
    public FailedFuture(Throwable cause) {
        tryFail(cause);
    }

    /**
     * Creates a failed result with a new throwable carrying the message.
     * @param message failure description
     */
    public FailedFuture(String message) {
        this(new Throwable(message));
    }
}
