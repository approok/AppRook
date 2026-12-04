package com.approok.core.async;

import com.approok.core.Context;

/**
 * An observable, single-assignment result. Register an {@link #onComplete} handler to
 * observe either outcome. The built-in implementation invokes callbacks on the thread
 * that settles the future, or on the registering thread if it has already settled.
 * @param <T> successful result type
 */
public interface Future<T> extends AsyncResult<T> {

	/**
	 * {@inheritDoc}
	 */
	T result();

	/**
	 * {@inheritDoc}
	 */
	Throwable cause();

	/**
	 * Creates a pending future with an optional deferred producer. Start the producer through
	 * {@link #tryCompleteOnContext(Context)} or include the future in a {@link Futures} aggregate.
	 * The producer receives a writable promise so it can complete now or after downstream work.
	 *
	 * {@snippet :
	 * import com.approok.core.Context;
	 * import com.approok.core.async.Future;
	 *
	 * static Future<String> loadOn(Context context) {
	 *     Future<String> result = Future.future(promise -> promise.complete("ready"));
	 *     result.tryCompleteOnContext(context);
	 *     return result;
	 * }
	 * }
	 *
	 * @param <T> success value type
	 * @param handler deferred producer, or {@code null} to create a future with no producer
	 * @return pending future
	 */
	public static <T> Future<T> future(Handler<Promise<T>> handler) {

		return new PromiseImpl<T>(handler).future();
	}

	/**
	 * Registers separate callbacks for success and failure.
	 * @param listener non-null observer
	 */
	public void addListener(Listener<T> listener);

	/**
	 * Creates an already successful future.
	 * @param <T> value type
	 * @param result successful result, possibly null
	 * @return the settled future
	 */
	static <T> SucceededFuture<T> succeededFuture(T result) {
		return new SucceededFuture<T>(result);
	}

	/**
	 * Creates an already successful future with a null result.
	 * @param <T> value type
	 * @return the settled future
	 */
	static <T> SucceededFuture<T> succeededFuture() {
		return new SucceededFuture<T>();
	}

	/**
	 * Create a failed future with the given failure cause.
	 *
	 * @param cause the failure cause
	 * @param <T> the result type
	 * @return the future
	 */
	static <T> FailedFuture<T> failedFuture(Throwable cause) {
		return new FailedFuture<T>(cause);
	}

	/**
	 * Create a failed future with the given failure message.
	 *
	 * @param message the failure message
	 * @param <T> the result type
	 * @return the future
	 */
	static <T> FailedFuture<T> failedFuture(String message) {
		return new FailedFuture<T>(message);
	}

	/**
	 * Observes either terminal outcome. A callback can run before this method returns.
	 * @param handler non-null result observer
	 * @return this future
	 */
	Future<T> onComplete(Handler<AsyncResult<T>> handler);

	/**
	 * Observes successful completion, including success with null.
	 * @param handler callback receiving the successful value
	 * @return this future
	 */
	default Future<T> onSuccess(Handler<T> handler) {
		return onComplete(ar -> {
			if (ar.succeeded()) {
				handler.handle(ar.result());
			}
		});
	}

	/**
	 * Observes unsuccessful completion.
	 * @param handler callback receiving the cause
	 * @return this future
	 */
	default Future<T> onFailure(Handler<Throwable> handler) {
		return onComplete(ar -> {
			if (ar.failed()) {
				handler.handle(ar.cause());
			}
		});
	}

	/**
	 * Attempts to settle the future successfully.
	 * @param result value to publish, possibly null
	 * @return true only if this call settled the future
	 */
	public boolean tryComplete(T result);

	/**
	 * Attempts to start a pending deferred producer on the supplied context. For AppRook futures,
	 * only the first starter runs the producer, including when an aggregate also attempts to start
	 * it. A scheduling failure fails the future. Calls on completed futures or futures without a
	 * producer have no effect.
	 *
	 * @param context active context whose event loop should run the producer
	 */
	public void tryCompleteOnContext(Context context);

	/** {@return true once either terminal outcome has been published} */
	public boolean isComplated();

}
