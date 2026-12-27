package com.approok.core.threading;

/**
 * A task that carries a mutable payload into {@link #run()}. Set the payload before
 * starting the thread. Use separate task instances for concurrent runs that need
 * different payloads. Each instance can also be used wherever a {@link WiRunnable}
 * of the same payload type is accepted.
 *
 * @param <T> payload type
 * @since 1.0.0
 */
public abstract class AppRookRunnable<T> extends WiRunnable<T> {

	/** Creates a task with a null payload. */
	public AppRookRunnable() {
		super();
	}

	/**
	 * Creates a task with the supplied payload.
	 *
	 * @param data initial payload, possibly null
	 */
	public AppRookRunnable(T data) {
		super(data);
	}
}
