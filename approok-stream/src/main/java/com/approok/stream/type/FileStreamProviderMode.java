package com.approok.stream.type;

/** Identifies a file stream opened for reading or writing. */
public enum FileStreamProviderMode {

	/** Input. */
	INPUT(0), /** Output. */ OUTPUT(1);


	private final int value;

	FileStreamProviderMode(int value) {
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
