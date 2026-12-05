package com.approok.security.type;

/** Names for challenge types accepted in security configuration. */
public enum CaptchaType {
	/** Image CAPTCHA type. */
	WILABS_IMAGE("WILABS_IMAGE"), /** Google recaptcha. */ GOOGLE_RECAPTCHA("GOOGLE_RECAPTCHA");

	/** Cached array of declared constants in declaration order. */
	public static final CaptchaType[] VALUES = CaptchaType.values();

	/** Value. */
	public final String value;

	CaptchaType(String value) {
		this.value = value;
	}

	/**
	 * Finds the constant whose configured label matches without regard to case.
	 * @param value label to parse
	 * @return the matching constant
	 * @throws IllegalArgumentException if the input is null or unrecognized
	 */
	public static CaptchaType of(String value) {
		for (CaptchaType captchaType : VALUES) {
			if (captchaType.value.equalsIgnoreCase(value)) {
				return captchaType;
			}
		}

		throw new IllegalArgumentException("Could not find an appropriate captchaType for the value [" + value + "].");
	}
}