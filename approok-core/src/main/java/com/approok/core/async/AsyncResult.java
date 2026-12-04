package com.approok.core.async;

/**
 * Describes how an asynchronous operation finished. Check {@link #succeeded()} before reading the
 * result because a successful value can also be {@code null} . Both state checks are false while
 * the operation is pending. Implement this interface for an adapter that needs to report its own
 * outcome, using the same state and cause conventions.
 *
 * @param <T> success value type
 * @author muharrem ugurelli
 */
public interface AsyncResult<T> {

	/** {@return the successful value, possibly null, or null while pending or failed} */
	T result();

	/** {@return the failure cause, or null while pending or successful} */
	Throwable cause();
	
	/** {@return true after successful completion, including success with a null value} */
	boolean succeeded();
	
	/** {@return true after unsuccessful completion} */
	boolean failed();

	/** {@return the same state as {@link #failed()}} */
	default boolean isFailed() {
		return failed();
	}
	
}
