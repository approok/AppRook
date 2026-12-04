package com.approok.security.type;

/** Labels used by authorization consumers to identify the kind of permission requirement. */
public enum AuthorityType {
	/** Any. */
	ANY("*"),
	/** Role. */
	ROLE("role"),
	/** Specific. */
	SPECIFIC("specific"),
	/** Path. */
	PATH("path"), 
	/** Runtime. */
	RUNTIME("runtime");
	/** Cached array of declared constants in declaration order. */
	public static final AuthorityType[] VALUES = AuthorityType.values();

	/** Value. */
	public final String value;

	AuthorityType(String value) {
		this.value = value;
	}

	/**
	 * Finds the constant whose configured label matches without regard to case.
	 * @param value label to parse
	 * @return the matching constant
	 * @throws IllegalArgumentException if the input is null or unrecognized
	 */
	public static AuthorityType of(String value) {
		for (AuthorityType authorityType : VALUES) {
			if (authorityType.value.equalsIgnoreCase(value)) {
				return authorityType;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate AuthorityType for the value [" + value + "].");
	}
}
