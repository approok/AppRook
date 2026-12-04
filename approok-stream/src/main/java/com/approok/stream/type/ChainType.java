package com.approok.stream.type;

/** Identifies the source representation of a transfer chain. */
public enum ChainType {

	/** Buffer. */
	BUFFER(1), /** File. */ FILE(2), /** Socket. */ SOCKET(3);

	private final int value;

	ChainType(int value) {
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
	public static ChainType valueOf(int val) {
		for (int i = 0; i < ChainType.values().length; i++) {
			if (val == i) {
				return ChainType.values()[i];
			}

		}
		return null;
	}
}
