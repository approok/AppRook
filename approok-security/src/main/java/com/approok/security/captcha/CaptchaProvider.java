package com.approok.security.captcha;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.security.Captcha;

/**
 * Creates challenges and checks answers for an application. Observe the callback before
 * using the challenge or accepting the supplied answer.
 */
public interface CaptchaProvider {

	/**
	 * Creates and registers an image challenge.
	 * @param length positive number of answer characters
	 * @param handler receives the created challenge or failure
	 */
	public void createCaptcha(int length,Handler<AsyncResult<Captcha>> handler);

	/**
	 * Checks a submitted answer against the retained challenge.
	 * @param id identifier received at challenge creation
	 * @param val submitted answer
	 * @param deleteCaptcha whether to request cleanup after a successful match
	 * @param handler receives the match result or failure
	 */
	public void validateCaptcha(String id, String val,boolean deleteCaptcha, Handler<AsyncResult<Boolean>> handler);

}
