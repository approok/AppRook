package com.approok.core.threading;

import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Creates unstarted, non-daemon {@link WiThread} workers for direct use or for an executor.
 * Names append a per-factory counter starting at zero. When used directly the caller starts
 * the thread. When passed to an executor the executor manages worker lifetime.
 */
public class WiThreadFactory implements ThreadFactory {

	private final static String DEFAULT_THREAD_NAME_PREFIX = "wi-thread-";
	private final AtomicInteger threadCount = new AtomicInteger(0);

	private final String threadNamePrefix;

	/** Creates a factory with the default {@code wi-thread-} prefix. */
	public WiThreadFactory() {
		this.threadNamePrefix = DEFAULT_THREAD_NAME_PREFIX;
	}

	/**
	 * Creates a factory with the supplied prefix. A null prefix appears as the text
	 * {@code null} in generated names.
	 * @param threadPrefix prefix before the sequence number
	 */
	public WiThreadFactory(String threadPrefix) {
		this.threadNamePrefix = threadPrefix;
	}

	static String nextThreadName(WiThreadFactory factory) {
		return factory.threadNamePrefix + factory.threadCount.getAndIncrement();
	}

	/**
	 * Creates an unstarted non-daemon worker.
	 * @param r task to run, or null for no task
	 * @return worker marked by {@link WiThread#isWorker()}
	 */
	@Override
	public Thread newThread(Runnable r) {
		return new WiThread(r, nextThreadName(this), true);
	}

	/**
	 * Sets the payload on the supplied task before returning its thread. The task holds the
	 * original reference until it is replaced.
	 *
	 * @param r task to receive the payload
	 * @param data payload, possibly null
	 * @return an unstarted worker with the next name in this factory's sequence
	 * @throws NullPointerException if the task is null
	 */
	public Thread newThread(WiRunnable<Object> r, Object data) {
		return new WiThread(r, nextThreadName(this), data, true);
	}

}
