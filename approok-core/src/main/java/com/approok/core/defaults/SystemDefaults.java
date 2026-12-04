package com.approok.core.defaults;

import java.util.concurrent.TimeUnit;

/**
 * Supplies the event bus address shared by the HTTP security configuration and token validation
 * service. Use the constant when registering a validator or choosing where to send a token.
 * If the application overrides the address, configure both ends with the same value.
 * The protected fields provide pool sizes and timing defaults for subclasses.
 */
public class SystemDefaults {

	/**
	 * Default event bus address for token validation requests. The sender and
	 * the validation service must use the same address.
	 */
	public static final String DEFAULT_SERVICE_AUTH_VALIDATE_ANNOUNCE_ADDRESS = "eba-auth-token-validate";

	/** Default number of threads in a verticle's worker pool. */
	protected static final int DEFAULT_VERTICLE_WORKER_POOL_SIZE = 16;

	/** Default number of threads in a verticle's internal blocking pool. */
	protected static final int DEFAULT_VERTICLE_INTERNAL_BLOCKING_POOL_SIZE = 16;

	/** Time unit for {@link #DEFAULT_VERTICLE_WARNING_EXCEPTION_TIMEOUT}. */
	protected static final TimeUnit DEFAULT_VERTICLE_WARNING_EXCEPTION_TIME_UNIT = TimeUnit.MILLISECONDS;

	/**
	 * Default elapsed time threshold for a blocked-thread warning, in
	 * {@link #DEFAULT_VERTICLE_WARNING_EXCEPTION_TIME_UNIT}.
	 */
	protected static final long DEFAULT_VERTICLE_WARNING_EXCEPTION_TIMEOUT = 20_000;

	/** Time unit for {@link #DEFAULT_VERTICLE_BLOCKING_THREAD_CHECK_INTERVAL}. */
	protected static final TimeUnit DEFAULT_VERTICLE_BLOCKING_THREAD_CHECK_INTERVAL_UNIT = TimeUnit.MILLISECONDS;

	/**
	 * Default interval between blocked-thread checks, in
	 * {@link #DEFAULT_VERTICLE_BLOCKING_THREAD_CHECK_INTERVAL_UNIT}.
	 */
	protected static final long DEFAULT_VERTICLE_BLOCKING_THREAD_CHECK_INTERVAL = 100_000;

	/** Creates a defaults holder. All defaults can be read without constructing an instance. */
	public SystemDefaults() {
	}
}
