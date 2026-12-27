package com.approok.auth;

import java.util.Base64;
import java.util.List;
import java.util.Map.Entry;

import org.apache.commons.codec.net.URLCodec;

import com.approok.auth.lib.UtilAuth;
import com.approok.cache.SystemCache;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.AppRookUUID;
import com.approok.security.OTPConfig;
import com.approok.security.utils.UtilOTP;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;

import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Handles time-based one-time password enrollment and verification.
 * @author muharrem ugurelli
 */
@Service(rootPath = "otp", version = "5.9.2")
public class ControllerAuthOTP extends AbstractController {

	/** Creates a controller auth OTP with default field values. */
	public ControllerAuthOTP() {
	}

	/**
	 * Prepares a QR image for the requested enrollment.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "getQRCode", authorities = "PATH")
	public void getQRCode(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();
		JsonObject auth = (JsonObject) routingContext.data().get("auth");
		try {

			OTPConfig otpConfig = application().getAuthOptions().getOtpConfig();

			JsonObject result = new JsonObject();
			String key = UtilOTP.generateSecretKey();
			String com = new URLCodec().encode(otpConfig.getIssuer(), ("UTF-8")).replace("+", "%20");
			String otpUrl = "otpauth://totp/" + com;
			if (otpConfig.isShowUserNemeInOtpUrl()) {
				otpUrl += "%20%28" + auth.getJsonObject("claim").getString("userName") + "%29";
			}

			otpUrl += "?secret=" + key;
			String qrData = new String(Base64.getEncoder().encode(UtilOTP.generateQRCode(otpUrl)));
			result.put("qrCode", qrData);
			String otpKeyId = AppRookUUID.timeBasedUUID().toString();
			application().caching().getCache(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_OTP).put(otpKeyId, key);
			result.put("otpKeyId", otpKeyId);
			HttpUtil.endResponse(response, HttpResponseStatus.OK, result);

		} catch (JsonDecodeException e) {
			endWithError(response, e, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			endWithError(response, e, HttpResponseStatus.INTERNAL_SERVER_ERROR);
		}
	}

	/**
	 * Checks a submitted enrollment or login code.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "checkOTPCode", authorities = "PATH")
	public void checkOTPCode(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();
		try {
			String otpCode = routingContext.getBodyAsJsonObject().getString("otpCode");
			UtilAuth.doLogin(application(), routingContext, otpCode);
		} catch (JsonDecodeException e) {
			endWithError(response, e, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			endWithError(response, e, HttpResponseStatus.INTERNAL_SERVER_ERROR);
		}
	}

	/**
	 * Processes activation of one-time password authentication.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "enable2Fa", authorities = "PATH")
	public void enable2Fa(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();
		try {
			JsonObject auth = (JsonObject) routingContext.data().get("auth");
			String userId = auth.getJsonObject("claim").getString("userId");
			String otpCode = routingContext.getBodyAsJsonObject().getString("otpCode");
			String otpKeyId = routingContext.getBodyAsJsonObject().getString("otpKeyId");
			List<Entry<Object, Object>> systemKey = application().caching().getCache(SystemCache.CACHE_SYSTEM_AUTH_PROVIDER_OTP).localQuery((k, v) -> k.equals(otpKeyId));

			if (systemKey.isEmpty()) {
				HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST, "OTP key not found!");
				return;
			}

			if (UtilOTP.matchesCode(UtilOTP.getOTPCode(systemKey.get(0).getValue().toString()), otpCode)) {

				application().getUserRepository().updateUserOtpKey(userId, systemKey.get(0).getValue().toString(), hndlrUpdtUsrOtp -> {
					if (hndlrUpdtUsrOtp.succeeded()) {
						HttpUtil.endResponse(response, HttpResponseStatus.OK);
					} else {
						HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, hndlrUpdtUsrOtp.cause().getMessage());
					}
				});
			} else {
				HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, "Invalid OTP code!");
			}

		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
		}
	}

	@Override
	public AuthApplication application() {
		return (AuthApplication) super.application();
	}

}
