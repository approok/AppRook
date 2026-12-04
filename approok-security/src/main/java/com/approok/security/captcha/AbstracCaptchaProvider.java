package com.approok.security.captcha;

import com.approok.cache.Cache;
import com.approok.cache.SystemCache;
import com.approok.core.Context;
import com.approok.security.Captcha;

/**
 * Base class that looks up the challenge cache once at construction. Construct only
 * after the context's cache service has registered the challenge cache.
 */
public abstract class AbstracCaptchaProvider implements CaptchaProvider {

	private final Context context;
	private final Cache< Captcha> cacheCaptcha;

	/**
	 * Captures the context and its current challenge cache.
	 * @param context running context with the challenge cache already available
	 */
	public AbstracCaptchaProvider(Context context) {
		this.context = context;
		this.cacheCaptcha = context.caching().getWiCache(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_CAPTCHA);
	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/** {@return the application-owned challenge cache captured at construction} */
	public Cache< Captcha> getCacheCaptcha() {
		return cacheCaptcha;
	}

}
