package com.approok.security;

import java.io.Serializable;

import com.approok.security.type.AdditionalSecureLoginMode;

/**
 * Settings consumed by the login application when offering or requiring one-time codes.
 * Configure before creating the auth application.
 */
public class OTPConfig implements Serializable {

	/** Creates an OTP configuration with its default settings. */
	public OTPConfig() {
	}
	private static final long serialVersionUID = 5371400915097081803L;
	
	/** Mode. */
	private AdditionalSecureLoginMode mode = AdditionalSecureLoginMode.OPTIONAL;
	/** Issuer. */
	private String issuer;
	/** Show user neme in OTP URL. */
	private boolean showUserNemeInOtpUrl = true;
	/** OTP token use count. */
	private int otpTokenUseCount =3;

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



	/** {@return whether show user neme in OTP URL is set} */
	public boolean isShowUserNemeInOtpUrl() {
		return showUserNemeInOtpUrl;
	}

	/**
	 * Sets the show user neme in OTP URL.
	 *
	 * @param showUserNemeInOtpUrl new show user neme in OTP URL
	 */
	public void setShowUserNemeInOtpUrl(boolean showUserNemeInOtpUrl) {
		this.showUserNemeInOtpUrl = showUserNemeInOtpUrl;
	}

	/** {@return the issuer} */
	public String getIssuer() {
		return issuer;
	}

	/**
	 * Sets the issuer.
	 *
	 * @param issuer new issuer
	 */
	public void setIssuer(String issuer) {
		this.issuer = issuer;
	}

	/** {@return the configured use threshold for managed OTP tokens} */
	public int getOtpTokenUseCount() {
		return otpTokenUseCount;
	}

	/**
	 * Sets the configured use threshold for managed OTP tokens.
	 * @param otpTokenUseCount number of uses
	 */
	public void setOtpTokenUseCount(int otpTokenUseCount) {
		this.otpTokenUseCount = otpTokenUseCount;
	}
}
