package com.approok.security.type;

/** Supported JWT signature algorithm labels. Select a key source compatible with the algorithm. */
public enum Algorithms {

	/** Hs256. */
	HS256("HS256"),
	/** Hs384. */
	HS384("HS384"),
	/** Hs512. */
	HS512("HS512"),
	/** Rs256. */
	RS256("RS256"),
	/** Rs384. */
	RS384("RS384"),
	/** Rs512. */
	RS512("RS512"),
	/** Es256. */
	ES256("ES256"),
	/** Es384. */
	ES384("ES384"),
	/** Es512. */
	ES512("ES512");
	
	/** Cached array of declared constants in declaration order. */
	public static final Algorithms[] VALUES = Algorithms.values();

	/** Value. */
	public final String value;

	Algorithms(String value) {
		this.value = value;
	}

	/**
	 * Finds the constant whose configured label matches without regard to case.
	 * @param value label to parse
	 * @return the matching constant
	 * @throws IllegalArgumentException if the input is null or unrecognized
	 */
	public static Algorithms of(String value) {
		for (Algorithms algorithm : VALUES) {
			if (algorithm.value.equalsIgnoreCase(value)) {
				return algorithm;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate Algorithm for the value [" + value + "].");
	}
	
}
