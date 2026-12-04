package com.approok.core.type;

/** Tracks the creation and terminal outcome of an asynchronous message. */
public enum AsyncMessageStatus {
	/** Message constructed before a terminal result is known. */
	CREATED(0), /** Message carrying a successful outcome. */ SUCCEEDED(1), /** Message carrying a failed outcome. */ FAILED(2);

	private final int value;

	AsyncMessageStatus(int value) {
		this.value = value;
	}

	/** {@return the numeric identifier assigned to this constant} */
	public int getValue() {
		return value;
	}

	/**
	 * Looks up a constant by its zero-based position in declaration order.
	 * @param val zero-based ordinal
	 * @return the state at the given ordinal, or null if out of range
	 */
	public static AsyncMessageStatus valueOf(int val) {
		for (int i = 0; i <  AsyncMessageStatus.values().length; i++) {
			if (val ==i) {
				return AsyncMessageStatus.values()[i];
			}
			
		}
		return null;
	}
	
}
