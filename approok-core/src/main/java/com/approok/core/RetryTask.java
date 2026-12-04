package com.approok.core;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/**
 * A periodic check used by {@link Context#retry(RetryTask, Handler, int, int)}.
 * Each {@link #run()} is one attempt. Return to check again on the next tick,
 * or call {@link #complete(Object)} or {@link #fail(Throwable)} to finish.
 *
 * @param <T> successful result type
 */
public abstract class RetryTask<T> implements Runnable {

	private volatile Handler<AsyncResult<T>> completionHandler;

	/** Creates a task for one retry registration. */
	public RetryTask() {
	}

	/**
	 * Completes the registered check successfully.
	 * @param value successful result, which may be {@code null}
	 */
	public void complete(T value) {
		completionHandler.handle(Future.succeededFuture(value));
	}

	/**
	 * Ends the registered check with a failure.
	 * @param cause failure to report
	 */
	public void fail(Throwable cause) {
		completionHandler.handle(Future.failedFuture(cause));
	}

	void setCompletionHandler(Handler<AsyncResult<T>> handler) {
		completionHandler = handler;
	}
}
