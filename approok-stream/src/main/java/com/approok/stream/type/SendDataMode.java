package com.approok.stream.type;

/** Selects which chain links carry user-defined data in the transfer. */
public enum SendDataMode {

	/** First part. */
	FIRST_PART(1), /** All part. */ ALL_PART(2), /** Last part. */ LAST_PART(3), /** Never. */ NEVER(4);

	private final int value;

	SendDataMode(int value) {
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
	public static SendDataMode valueOf(int val) {
		for (int i = 0; i < SendDataMode.values().length; i++) {
			if (val == i) {
				return SendDataMode.values()[i];
			}

		}
		return null;
	}
}
