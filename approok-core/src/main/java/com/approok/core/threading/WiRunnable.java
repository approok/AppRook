package com.approok.core.threading;

/**
 * Carries a reference from the submitting thread to {@link #run()}. Assign the payload
 * before starting the thread. Each task has one mutable payload field. Use separate task
 * instances when overlapping invocations need different payloads.
 *
 * @param <T> payload type
 */
public abstract class WiRunnable<T> implements Runnable {

	private T data;

	/** Creates a task whose initial payload is {@code null}. */
	public WiRunnable() {

	}

	/**
	 * Creates a task with the given initial payload.
	 *
	 * @param data the initial payload, which may be {@code null}
	 */
	public WiRunnable(T data) {
		setData(data);
	}

	/**
	 * Returns the payload currently attached to this task.
	 *
	 * @return the payload, which may be {@code null}
	 */
	public T getData() {
		return data;
	}

	/**
	 * Replaces the payload attached to this task.
	 *
	 * @param data the replacement payload, which may be {@code null}
	 */
	public void setData(T data) {
		this.data = data;
	}

}
