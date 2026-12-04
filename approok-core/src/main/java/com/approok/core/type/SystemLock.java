package com.approok.core.type;

/** Names shared locks used by system services. */
public class SystemLock {

	/** Creates the holder for system lock names. */
	public SystemLock() {
	}

	/** Cache key used by log processing to coordinate access to a batch. */
	public static final String LOG_BATCH_OPS = "LOG_BATCH_OPS";

}
