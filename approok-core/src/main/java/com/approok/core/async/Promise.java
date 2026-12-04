package com.approok.core.async;

import com.approok.core.Context;
import com.approok.core.async.Listener.Listeners;

/**
 * Producer side of a single asynchronous result. Share {@link #future()} with observers
 * and retain the promise to publish the outcome. When several callbacks can race, use
 * the try methods to discover which callback settled the result.
 * @param <T> success value type
 */
public interface Promise<T> extends Future<T> {

	/**
	 * Publishes a successful value.
	 * @param result value to publish, possibly null
	 * @throws IllegalStateException if already settled
	 */
	default void complete(T result) {
		if (!tryComplete(result)) {
			throw new IllegalStateException("Result is already complete");
		}
	}

	/**
	 * Publishes success with a null value.
	 * @throws IllegalStateException if already settled
	 */
	default void complete() {
		if (!tryComplete()) {
			throw new IllegalStateException("Result is already complete");
		}
	}

	/**
	 * Publishes failure. The built-in implementation substitutes a cause if passed null.
	 * @param cause reason for failure
	 * @throws IllegalStateException if already settled
	 */
	default void fail(Throwable cause) {
		if (!tryFail(cause)) {
			throw new IllegalStateException("Result is already complete");
		}
	}

	/**
	 * Publishes a failure whose cause carries the supplied message.
	 * @param message failure description
	 * @throws IllegalStateException if already settled
	 */
	default void fail(String message) {
		if (!tryFail(message)) {
			throw new IllegalStateException("Result is already complete");
		}
	}

	/** {@return true if this call settled the promise successfully with a null result} */
	default boolean tryComplete() {
		return tryComplete(null);
	}

	/**
	 * {@inheritDoc}
	 */
	void tryCompleteOnContext(Context context);

	/**
	 * Attempts to publish a failure.
	 * @param cause failure to publish, with null replaced by a cause in the built-in implementation
	 * @return true if this call settled the promise
	 */
	boolean tryFail(Throwable cause);

	/**
	 * Attempts to publish a failure with the supplied message.
	 * @param message failure description
	 * @return true if this call settled the promise
	 */
	default boolean tryFail(String message) {
		return tryFail(new Throwable(message));
	}

	/**
	 * Creates a pending promise for a producer to complete.
	 * @param <T> success type
	 * @return a fresh writable promise
	 */
	static <T> PromiseImpl<T> promise() {
		return new PromiseImpl<>();
	}

	/**
	 * Creates a deferred promise as described by {@link Future#future(Handler)}.
	 * @param <T> success type
	 * @param handler producer started by a future aggregate
	 * @return a fresh writable promise
	 */
	static <T> PromiseImpl<T> promise(Handler<Promise<T>> handler) {
		return new PromiseImpl<>(handler);
	}

	/** {@return the observable future for this same outcome} */
	Future<T> future();

	/** {@return the legacy listener collection used during completion} */
	public Listeners<T> getListeners();
	


}
