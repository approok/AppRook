package com.approok.stream.type;

/** Identifies whether a transfer destination writes to a file or a socket. */
public enum OutputType {

	/** File. */
	FILE(0), /** Socket. */ SOCKET(1);

	private final int value;

	OutputType(int value) {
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
}
