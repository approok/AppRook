package com.approok.security;

import com.approok.security.captcha.CaptchaProvider;

/** Exposes the configured authentication components to controllers shared by application types. */
public interface AuthContext {  

	/** {@return authentication settings for this application} */
	AuthOptions getAuthOptions();

	/** {@return cipher settings for this application} */
	CipherOptions getCipherOptions();

	/** {@return the application's configured cipher service} */
	Cipher getCipher();

	/** {@return the provider used to issue and validate signed tokens} */
	AbstractJWTAuthProvider getAuthProvider();

	/** {@return the application's configured challenge provider} */
	CaptchaProvider getCaptchaProvider();
}
