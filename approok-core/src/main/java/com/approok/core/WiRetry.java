package com.approok.core;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/**
 * Legacy periodic check used by {@link Context#retry(WiRetry, Handler, int, int)}.
 *
 * @param <T> successful result type
 * @deprecated Use {@link RetryTask}.
 */
@Deprecated
public abstract class WiRetry<T> extends RetryTask<T> implements Runnable {

	/** Creates a retry controller before the context installs a completion handler. */
	public WiRetry() {
	}

	/** Completion callback installed by the context before it schedules the first attempt. */
	protected Handler<AsyncResult<T>> mComplateHandler;

	/**
	 * Signals success to the currently installed completion handler. Call after registration.
	 *
	 * @param result successful result, which may be {@code null}
	 */
	@Override
	public void complete(T result) {
		mComplateHandler.handle(Future.succeededFuture(result));
	}

	/**
	 * Signals terminal failure to the currently installed completion handler. Call after
	 * registration. Returning normally without signalling allows the next scheduled attempt.
	 *
	 * @param cause failure to report
	 */
	@Override
	public void fail(Throwable cause) {
		mComplateHandler.handle(Future.failedFuture(cause));
	}

	/**
	 * Replaces the handler used by {@link #complete(Object)} and {@link #fail(Throwable)}.
	 * {@link Context#retry(WiRetry, Handler, int, int)} installs its own handler before it
	 * starts the schedule.
	 *
	 * @param handler non-null callback to receive completion
	 * @deprecated Pass the terminal callback to {@link Context#retry(RetryTask, Handler, int, int)}.
	 */
	@Deprecated
	public void onComplate(Handler<AsyncResult<T>> handler) {
		this.mComplateHandler = handler;
	}

	@Override
	void setCompletionHandler(Handler<AsyncResult<T>> handler) {
		onComplate(handler);
	}

}
