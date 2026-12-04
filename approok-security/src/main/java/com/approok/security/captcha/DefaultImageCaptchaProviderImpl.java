package com.approok.security.captcha;

import java.util.Objects;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.security.Captcha;
import static com.approok.cache.query.expr.Q.*;

/**
 * Uses the local cache view to check exact answer text. Validation submits cleanup
 * when requested or on an unsuccessful match. Cache writes and removals have their own
 * asynchronous completion.
 */
public class DefaultImageCaptchaProviderImpl extends AbstracCaptchaProvider {

	/**
	 * Uses the context's initialized challenge cache.
	 * @param context running application context
	 */
	public DefaultImageCaptchaProviderImpl(Context context) {
		super(context);
	}

	@Override
	public void createCaptcha(int length, Handler<AsyncResult<Captcha>> handler) {
		try {
			Captcha captcha = Captcha.create(length);
			getCacheCaptcha().put(captcha.getId(), captcha);
			handler.handle(Future.succeededFuture(captcha));
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	@Override
	public void validateCaptcha(String id, String val, boolean deleteCaptcha, Handler<AsyncResult<Boolean>> handler) {
		try {
			Objects.requireNonNull(getCacheCaptcha(), "Captcha cache is null !");
			boolean result = (getCacheCaptcha().get(id) != null && getCacheCaptcha().get(id) != null && getCacheCaptcha().get(id).getVal().equals(val)) ? true : false;
			if (deleteCaptcha || !result) {
				getCacheCaptcha().remove(key("key").eq(id).end());
			}
			handler.handle(Future.succeededFuture(result));
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

}
