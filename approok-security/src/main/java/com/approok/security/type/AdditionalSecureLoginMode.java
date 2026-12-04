package com.approok.security.type;

/** Policy selector for required, optional or disabled additional login checks. */
public enum AdditionalSecureLoginMode {
	/** Required. */
	REQUIRED("REQUIRED"), /** Optional. */ OPTIONAL("OPTIONAL"), /** Disabled. */ DISABLED("DISABLED");

	/** Cached array of declared constants in declaration order. */
	public static final AdditionalSecureLoginMode[] VALUES = AdditionalSecureLoginMode.values();

	/** Value. */
	public final String value;

	AdditionalSecureLoginMode(String value) {
		this.value = value;
	}

	/**
	 * Finds the constant whose configured label matches without regard to case.
	 * @param value label to parse
	 * @return the matching constant
	 * @throws IllegalArgumentException if the input is null or unrecognized
	 */
	public static AdditionalSecureLoginMode of(String value) {
		for (AdditionalSecureLoginMode otpLoginMode : VALUES) {
			if (otpLoginMode.value.equalsIgnoreCase(value)) {
				return otpLoginMode;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate AdditionalSecureLoginMode for the value [" + value + "].");
	}
}