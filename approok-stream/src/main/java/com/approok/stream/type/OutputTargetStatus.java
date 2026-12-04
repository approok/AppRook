package com.approok.stream.type;

/** Indicates whether a transfer destination is created, ready or failed. */
public enum OutputTargetStatus {

	/** Created. */
	CREATED(1), /** Ready. */ READY(2), /** Failed. */ FAILED(3);

	private final int value;

	OutputTargetStatus(int value) {
		this.value = value;
	}

	/**
	 * Returns this constant's assigned numeric code.
	 *
	 * @return configured code
	 */
	public int getValue() {
		return value;
	}

	/**
	 * Looks up a constant by its zero-based declaration position. The positions follow enum ordinals.
	 *
	 * @param val zero-based position
	 * @return matching constant, or {@code null} when out of range
	 */
	public static OutputTargetStatus valueOf(int val) {
		for (int i = 0; i < OutputTargetStatus.values().length; i++) {
			if (val == i) {
				return OutputTargetStatus.values()[i];
			}

		}
		return null;
	}
}
