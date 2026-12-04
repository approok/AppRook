package com.approok.core;

/**
 * The outcome of one attempt started by {@link Context#retryAsync}.
 * The first signal wins. Signals may come from any thread and are ignored once
 * the attempt has been decided, timed out, or cancelled.
 *
 * @param <T> successful result type
 */
public interface RetryAttempt<T> {

	/**
	 * Ends the retry successfully.
	 * @param value successful result, which may be {@code null}
	 */
	void complete(T value);

	/** Requests another attempt after the current work has finished. */
	void retry();

	/**
	 * Stops retrying and reports a failure.
	 * @param cause failure to report
	 */
	void fail(Throwable cause);
}
