package com.approok.security.type;

/** Tracks creation, use, expiration, deletion and replacement in managed token metadata. */
public enum TokenStatus {

	/** Created. */
	CREATED("CREATED"),
	/** Used. */
	USED("USED"),
	/** Expired. */
	EXPIRED("EXPIRED"),
	/** Deleted. */
	DELETED("DELETED"),
	/** Renewed. */
	RENEWED("RENEWED");
	
	/** Cached array of declared constants in declaration order. */
	public static final TokenStatus[] VALUES = TokenStatus.values();

	/** Value. */
	public final String value;

	TokenStatus(String value) {
		this.value = value;
	}

	/**
	 * Finds the constant whose configured label matches without regard to case.
	 * @param value label to parse
	 * @return the matching constant
	 * @throws IllegalArgumentException if the input is null or unrecognized
	 */
	public static TokenStatus of(String value) {
		for (TokenStatus  tokenStatus: VALUES) {
			if (tokenStatus.value.equalsIgnoreCase(value)) {
				return tokenStatus;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate TokenStatus for the value [" + value + "].");
	}
}
