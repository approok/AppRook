package com.approok.core.log;

import com.approok.core.utils.ANSI;

import java.util.concurrent.atomic.AtomicBoolean;

/** Provides logging for process-level messages. */
public class ProcessLog {

	private String message;
	private int width = 100;
	private int length;
	/** Current position. */
	protected int mCurrentPosition;
	private final AtomicBoolean closed = new AtomicBoolean(true);

	/**
	 * Creates a process log with the supplied message and length.
	 *
	 * @param message message text
	 * @param length number of items or bytes in the requested range
	 */
	public ProcessLog(String message, int length) {
		this.length = length;
		this.message = message;
	}

	/**
	 * Updates the recorded work position and renders progress to the console.
	 *
	 * @param position completed work units, or {@code -1} to render without changing the recorded position
	 */
	public void set(int position) {

		if (position != -1) {
			mCurrentPosition = position;
		}

		int ratio = mCurrentPosition * 100 / length;

		if (closed.get()) {
			closed.set(false);
			System.out.print(ANSI.ANSI_PURPLE + " ");
		}
		System.out.print("\r");

		System.out.print(message + "(" + mCurrentPosition + "/" + length + ") :[");

		for (int i = 0; i < width; i++) {
			int k = i * 100 / width;
			if (ratio >= k) {
				System.out.print("█");
			} else {
				System.out.print("_");
			}
		}
		System.out.print("] %" + ratio);
	}

	/** Closes this process log. */
	public void close() {
		closed.set(true);
		System.out.println();
		System.out.print("\r" + ANSI.ANSI_RESET);
	}

	/** {@return the message} */
	public String getMessage() {
		return message;
	}

	/**
	 * Sets the message.
	 *
	 * @param message new message
	 */
	public void setMessage(String message) {
		this.message = message;
	}

	/** {@return the length} */
	public int getLength() {
		return length;
	}

	/**
	 * Sets the length.
	 *
	 * @param length new length
	 */
	public void setLength(int length) {
		this.length = length;
	}

	/** {@return the width} */
	public int getWidth() {
		return width;
	}

	/**
	 * Sets the width.
	 *
	 * @param width new width
	 */
	public void setWidth(int width) {
		this.width = width;
	}

	/** {@return the closed} */
	public AtomicBoolean getClosed() {
		return closed;
	}

}
