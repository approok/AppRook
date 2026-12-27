package com.approok.core.threading;

/**
 * An unstarted {@link WiThread} with an application-defined worker flag.
 * Changing the flag with {@link #setWorker(boolean)} leaves the daemon status
 * unchanged. Use {@link AppRookThreadFactory} for consistently named workers.
 *
 * @since 1.0.0
 */
public class AppRookThread extends WiThread {

	/**
	 * Creates a thread that inherits the creator's daemon status and starts with
	 * its worker flag clear.
	 *
	 * @param target task to run, or null for no task
	 * @param name thread name
	 * @throws NullPointerException if the name is null
	 */
	public AppRookThread(Runnable target, String name) {
		super(target, name);
	}

	/**
	 * Creates a non-daemon thread with the supplied worker flag.
	 *
	 * @param target task to run, or null for no task
	 * @param name thread name
	 * @param worker whether to mark this thread as a worker
	 * @throws NullPointerException if the name is null
	 */
	public AppRookThread(Runnable target, String name, boolean worker) {
		super(target, name, worker);
	}

	/**
	 * Attaches the payload to an {@code AppRookRunnable<Object>} or an existing
	 * {@code WiRunnable<Object>} before returning an unstarted non-daemon thread.
	 *
	 * @param target task to receive the payload and run
	 * @param name thread name
	 * @param data payload, possibly null
	 * @param worker whether to mark this thread as a worker
	 * @throws NullPointerException if the name or target is null
	 */
	public AppRookThread(WiRunnable<Object> target, String name, Object data, boolean worker) {
		super(target, name, data, worker);
	}
}
