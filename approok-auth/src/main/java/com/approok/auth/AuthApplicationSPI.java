package com.approok.auth;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.security.Token;
import com.approok.security.user.User;

import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Application hooks around credential checks, token creation and validation. Complete
 * callbacks that receive a handler so the calling workflow can respond.
 */
public interface AuthApplicationSPI {

	/**
	 * To handle when user successfully logged in
	 *
	 * @param userId user ID for this operation
	 * @param token token for this operation
	 * @param withForcedCaptcha
	 *                          <p>
	 *                          true: if this is a successful login with forced
	 *                          captcha
	 *                          <p>
	 *                          false: if this is a basic successful login
	 *
	 * @param handler           SPI result handler
	 *                          <p>
	 *                          if replied as success the {@link AuthApplication}
	 *                          return the response with the token
	 *                          <p>
	 *                          if replied as failed the {@link AuthApplication}
	 *                          return the response
	 *                          {@link HttpResponseStatus#UNAUTHORIZED} state and
	 *                          given exception message and
	 *                          <p>
	 *                          token will removed from managed tokens
	 */
	public void loginAttemptSucceeded(String userId, Token token, boolean withForcedCaptcha,
			Handler<AsyncResult<Void>> handler);

	/**
	 * To handle when login attempt failed
	 * 
	 * @param loginRequest the login request body
	 * @param response     changeable login attempt response
	 * @param cause        cause of the fail
	 * @param handler      to customize cause of the failed account
	 *                     <p>
	 *                     if replied as success the {@link AuthApplication} return
	 *                     the changed response with status as
	 *                     {@link HttpResponseStatus#UNAUTHORIZED}
	 *                     <p>
	 *                     if replied as failed the {@link AuthApplication} return
	 *                     the response
	 *                     {@link HttpResponseStatus#INTERNAL_SERVER_ERROR} state
	 *                     and given exception message
	 */
	public void loginAttemptFailed(JsonObject loginRequest, JsonObject response, Throwable cause,
			Handler<AsyncResult<Void>> handler);

	/**
	 * Observes a failed challenge check.
	 * @param loginRequest original login request
	 * @param captchaId identifier of the stored challenge
	 * @param enteredCaptcha answer submitted by the caller
	 */
	public void wrongCaptchaEntered(JsonObject loginRequest, String captchaId, String enteredCaptcha);

	/**
	 * To handle when any token is generated
	 *
	 * @param token token for this operation
	 * @param handler to return the token as originally or modified or failed
	 */
	public void tokenGenerated(Token token, Handler<AsyncResult<Token>> handler);

	/**
	 * Allows the application to prepare a claim before token creation.
	 * @param claim application claim being constructed
	 * @param user authenticated user
	 * @param handler supplies the accepted claim or a failure
	 */
	public void tokenClaimGenerated(JsonObject claim, User user, Handler<AsyncResult<JsonObject>> handler);

	/**
	 * Observes the provider's verification outcome and can supply a token result.
	 * A rejection cannot be promoted to a valid session. After the expiration cutover,
	 * both the verified token and a valid replacement must have an expiration.
	 * @param token token returned by verification
	 * @param isValid provider's validity decision
	 * @param handler supplies the accepted token or a failure
	 */
	public void tokenValidated(Token token, boolean isValid, Handler<AsyncResult<Token>> handler);

	/**
	 * To handle when 2FA authentication enabled for the user
	 *
	 * @param userId user ID for this operation
	 * @param otpKey key for one-time password verification
	 */
	public void otpEnabled(String userId, String otpKey);

	/**
	 * To handle when login attempt occurred with wrong OTP code
	 *
	 * @param userId user ID for this operation
	 * @param otpCode OTP code for this operation
	 */
	public void wrongOTPCodeEntered(String userId, String otpCode);

}
