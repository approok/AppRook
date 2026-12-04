package com.approok.core.threading;

/**
 * A thread with an application-defined worker flag. Use {@link WiThreadFactory} when a pool
 * needs consistently named, non-daemon workers. Call {@link #start()} to run the target on
 * the new thread. Changing the flag only changes what {@link #isWorker()} reports.
 */
public class WiThread extends Thread {

	private boolean worker;


	/**
	 * Creates an unstarted thread with inherited daemon status and its worker marker clear.
	 * @param target task to run, or null for no task
	 * @param name non-null thread name
	 * @throws NullPointerException if the name is null
	 */
	public WiThread(Runnable target, String name) {
		super(target, name);
	}

	/**
	 * Creates an unstarted non-daemon thread with the supplied worker marker.
	 * @param target task to run, or null for no task
	 * @param name non-null thread name
	 * @param worker whether to set the worker marker
	 * @throws NullPointerException if the name is null
	 */
	public WiThread(Runnable target, String name, boolean worker) {
		super(target, name);
		super.setDaemon(false);
		setWorker(worker);
	}

	/**
	 * Attaches the payload before returning an unstarted non-daemon thread.
	 * @param target task to receive the payload and run
	 * @param name thread name
	 * @param data payload, possibly null
	 * @param worker whether to set the worker marker
	 * @throws NullPointerException if the name or task is null
	 */
	public WiThread(WiRunnable<Object> target, String name, Object data, boolean worker) {
		super(target, name);
		super.setDaemon(false);
		target.setData(data);
		setWorker(worker);
	}

	/**
	 * Returns whether this thread is marked as a worker.
	 *
	 * @return {@code true} if the worker marker is set
	 */
	public boolean isWorker() {
		return worker;
	}

	/**
	 * Assigns the worker marker.
	 *
	 * @param worker whether to mark the thread as a worker
	 */
	public void setWorker(boolean worker) {
		this.worker = worker;
	}


}
