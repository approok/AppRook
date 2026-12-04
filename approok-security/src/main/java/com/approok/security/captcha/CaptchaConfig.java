package com.approok.security.captcha;

import java.io.Serializable;

import com.approok.security.type.AdditionalSecureLoginMode;

/**
 * Login policy for when the application asks for an image challenge and how long the
 * answer text should be.
 */
public class CaptchaConfig implements Serializable {

	/** Creates a captcha configuration with its default settings. */
	public CaptchaConfig() {
	}

	private static final long serialVersionUID = 7035667084990863958L;
	
	/** Mode. */
	private AdditionalSecureLoginMode mode = AdditionalSecureLoginMode.OPTIONAL;
	/** Captcha lenth. */
	private int captchaLenth = 6;
	/** Force captcha wrong entries. */
	private int forceCaptchaWrongEntries = 1;

	/** {@return the mode} */
	public AdditionalSecureLoginMode getMode() {
		return mode;
	}

	/**
	 * Sets the mode.
	 *
	 * @param mode new mode
	 */
	public void setMode(AdditionalSecureLoginMode mode) {
		this.mode = mode;
	}

	/** {@return the configured character length of the answer} */
	public int getCaptchaLenth() {
		return captchaLenth;
	}

	/**
	 * Sets the number of characters to generate for a challenge.
	 * @param captchaLenth requested character count
	 */
	public void setCaptchaLenth(int captchaLenth) {
		this.captchaLenth = captchaLenth;
	}

	/** {@return the force captcha wrong entries} */
	public int getForceCaptchaWrongEntries() {
		return forceCaptchaWrongEntries;
	}

	/**
	 * Sets the force captcha wrong entries.
	 *
	 * @param forceCaptchaWrongEntries new force captcha wrong entries
	 */
	public void setForceCaptchaWrongEntries(int forceCaptchaWrongEntries) {
		this.forceCaptchaWrongEntries = forceCaptchaWrongEntries;
	}

}
