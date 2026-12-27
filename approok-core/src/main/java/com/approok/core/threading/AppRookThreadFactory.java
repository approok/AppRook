package com.approok.core.threading;

/**
 * Creates unstarted, non-daemon {@link AppRookThread} workers. Both factory
 * methods share a per-factory sequence starting at zero. This factory can be
 * passed to existing callers that accept a {@link WiThreadFactory}.
 *
 * @since 1.0.0
 */
public class AppRookThreadFactory extends WiThreadFactory {

	/** Creates a factory with the default {@code wi-thread-} prefix. */
	public AppRookThreadFactory() {
		super();
	}

	/**
	 * Creates a factory with the supplied name prefix.
	 *
	 * @param threadPrefix prefix before the sequence number, rendered as {@code null} if null
	 */
	public AppRookThreadFactory(String threadPrefix) {
		super(threadPrefix);
	}

	/**
	 * Creates a worker with the next name in this factory's sequence.
	 *
	 * @param r task to run, or null for no task
	 * @return an unstarted non-daemon worker
	 */
	@Override
	public AppRookThread newThread(Runnable r) {
		return new AppRookThread(r, nextThreadName(this), true);
	}

	/**
	 * Attaches the payload to the supplied task before the worker starts.
	 *
	 * @param r an {@code AppRookRunnable<Object>} or existing {@code WiRunnable<Object>}
	 * @param data payload, possibly null
	 * @return an unstarted non-daemon worker with the next name in the sequence
	 * @throws NullPointerException if the task is null
	 */
	@Override
	public AppRookThread newThread(WiRunnable<Object> r, Object data) {
		return new AppRookThread(r, nextThreadName(this), data, true);
	}
}
