package com.approok.core;

/** Reports the number of attempts made and the last exception thrown, if any. */
public final class RetryExhaustedException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/** Number of attempts made before exhaustion. */
	private final int attempts;

	RetryExhaustedException(int attempts, Throwable cause) {
		super("Retry exhausted after " + attempts + " attempt(s)", cause);
		this.attempts = attempts;
	}

	/** {@return the number of attempts made} */
	public int attempts() {
		return attempts;
	}
}
