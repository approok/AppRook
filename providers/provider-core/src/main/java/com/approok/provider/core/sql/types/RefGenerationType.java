package com.approok.provider.core.sql.types;


/** JDBC labels describing how a referenced value is generated. */
public enum RefGenerationType {

	/** Unknown. */
	UNKNOWN("UNKNOWN"),/** System. */ SYSTEM("SYSTEM" ), /** User. */ USER("USER" ), /** Derived. */ DERIVED("DERIVED" );

	/** Cached array of declared constants in declaration order. */
	public static final RefGenerationType[] VALUES = RefGenerationType.values();

	/** Value. */
	public final String value;

	RefGenerationType(String value) {
		this.value = value;
	}

	/**
	 * Looks up a generation label without regard to case.
	 *
	 * @param value label supplied by the driver
	 * @return corresponding generation type
	 * @throws IllegalArgumentException if there is no matching label
	 */
	public static RefGenerationType of(String value) {
		for (RefGenerationType refGenerationType : VALUES) {
			if (refGenerationType.value.equalsIgnoreCase(value)) {
				return refGenerationType;
			}
		}

		throw new IllegalArgumentException(
				"Could not find an appropriate refGenerationType for the value [" + value + "].");
	}
}
