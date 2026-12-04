package com.approok.security.type;

/** Selects the storage and comparison format used by a credential wrapper. */
public enum SecureObjectType {

	/** Hashed. */
	HASHED("HASHED"),
	/** Md5. */
	MD5("MD5"),
	/** Base64. */
	BASE64("BASE64"),
	/** Custom from secret. */
	CUSTOM_FROM_SECRET("CUSTOM_FROM_SECRET"),
	/** Custom from encoded. */
	CUSTOM_FROM_ENCODED("CUSTOM_FROM_ENCODED"),
	/** Pbkdf2. */
	PBKDF2("PBKDF2");
	
	/** Cached array of declared constants in declaration order. */
	public static final SecureObjectType[] VALUES = SecureObjectType.values();

	/** Value. */
	public final String value;

	SecureObjectType(String value) {
		this.value = value;
	}

	/**
	 * Finds the constant whose configured label matches without regard to case.
	 * @param value label to parse
	 * @return the matching constant
	 * @throws IllegalArgumentException if the input is null or unrecognized
	 */
	public static SecureObjectType of(String value) {
		for (SecureObjectType  secureObjectType: VALUES) {
			if (secureObjectType.value.equalsIgnoreCase(value)) {
				return secureObjectType;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate SecureObjectType for the value [" + value + "].");
	}
}
