package com.approok.core.async;

/**
 * A future initialized with a successful result, which can be null.
 *
 * @param <T> the value type
 */
public final class SucceededFuture<T> extends FutureImpl<T> {

    /**
     * Creates a result already available to listeners.
     * @param result success value, possibly null
     */
    public SucceededFuture(T result) {
        tryComplete(result);
    }

    /** Creates a successful result with a null value. */
    public SucceededFuture() {
        this(null);
    }
}
