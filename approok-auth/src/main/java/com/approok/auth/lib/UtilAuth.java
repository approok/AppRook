package com.approok.auth.lib;

import java.time.Instant;

import com.approok.auth.AuthApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.WiUUID;
import com.approok.security.AuthContext;
import com.approok.security.Token;
import com.approok.security.captcha.CaptchaConfig;
import com.approok.security.type.AdditionalSecureLoginMode;
import com.approok.security.user.User;
import com.approok.security.utils.UtilOTP;
import com.approok.web.HttpUtil;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;

import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Shared login and HTTP response workflow. Use the overload for the hosting
 * application's authentication context.
 */
public class UtilAuth {

	/** Creates an util auth with default field values. */
	public UtilAuth() {
	}

	/**
	 * Processes the authentication request and writes its login outcome to the response.
	 *
	 * @param context authentication application context
	 * @param routingContext current login request and response
	 * @param otpCode one-time code supplied during the login flow
	 */
	public static void doLogin(AuthApplication context, HttpRoutingContext routingContext, String otpCode) {

		try {
			HttpServerResponse response = routingContext.response();
			CaptchaConfig captchaConfig = context.getAuthOptions().getCaptchaConfig();
			JsonObject loginRequest = routingContext.getBodyAsJsonObject();
			final boolean captchaRequired = captchaConfig != null
					&& captchaConfig.getMode() == AdditionalSecureLoginMode.REQUIRED;
			final AdditionalSecureLoginMode otpMode = context.getAuthOptions().getOtpConfig() == null
					? AdditionalSecureLoginMode.DISABLED
					: context.getAuthOptions().getOtpConfig().getMode();

			if (otpCode == null) {

				/* CheckRequest */
				boolean validateJson = loginRequest != null && loginRequest.containsKey("userName")
						&& loginRequest.containsKey("password");

				if (!validateJson) {
					HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST,
							"The request body must be a JSON object which is included userName and password");
					return;
				}

				if (captchaRequired
						&& (!loginRequest.containsKey("captchaId") || !loginRequest.containsKey("captchaVal"))) {
					endLoginResponse(context, null, loginRequest, response, "failed", null, captchaRequired,
							"Captcha Required!", false, false);
					return;
				}
				context.getAuthProvider().authenticate(loginRequest.getString("userName"),
						loginRequest.getString("password"), handlerAuthenticate -> {
							User user = handlerAuthenticate.result();
							if (handlerAuthenticate.succeeded()) {
								doAuthenticate(context, loginRequest, captchaRequired, routingContext, user, false);
							} else {
								context.getAuthProvider().getUserRepository()
										.getUserByUserName(loginRequest.getString("userName"), hndlrGetUsrByName -> {
											if (hndlrGetUsrByName.succeeded()) {
												User matchedUser = hndlrGetUsrByName.result();
												if (matchedUser != null) {
													boolean otpEnabled = matchedUser.getOtpKey() != null
															&& otpMode != AdditionalSecureLoginMode.DISABLED;

													boolean captchaRequiredNow = captchaConfig != null
															&& captchaConfig.getMode() == AdditionalSecureLoginMode.OPTIONAL
															&& captchaConfig.getForceCaptchaWrongEntries() <= matchedUser
																	.getWrongLoginAttempts().get();

													context.getUserRepository().updateUserWrongEntriesAttempts(
															matchedUser.getId(),
															matchedUser.getWrongLoginAttempts().get() + 1, hndlrUpdt -> {
																if (hndlrUpdt.succeeded()) {
																	endLoginResponse(context, matchedUser.getId(),
																			loginRequest, response, "failed", null,
																			captchaRequired || captchaRequiredNow,
																			handlerAuthenticate.cause().getMessage(), false,
																			otpEnabled);
																} else {
																	endLoginResponse(context, matchedUser.getId(),
																			loginRequest, response, null, null,
																			captchaRequired || captchaRequiredNow,
																			hndlrUpdt.cause().getMessage(), false,
																			otpEnabled);
																}
															});
												} else {
													endLoginResponse(context, null, loginRequest, response, "failed", null,
															captchaRequired, handlerAuthenticate.cause().getMessage(),
															false, false);
												}
											} else {
												endLoginResponse(context, null, loginRequest, response, "failed", null,
														captchaRequired, hndlrGetUsrByName.cause().getMessage(), false,
														false);
											}
										});
							}
						});
			} else {

				JsonObject auth = (JsonObject) routingContext.data().get("auth");

				context.getUserRepository().getUserById(auth.getJsonObject("claim").getString("userId"), hndlrGetUser -> {
					try {
						if (hndlrGetUser.succeeded()) {
							User user = hndlrGetUser.result();
							if (user == null) {
								HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, "Invalid user!");
								return;
							}
							if (user.getOtpKey() == null) {
								HttpUtil.endResponse(response, HttpResponseStatus.NOT_ACCEPTABLE,
										"Two Factor Authentication is not enabled for this user yet!");
								return;
							}

							boolean otpEnabled = user.getOtpKey() != null && otpMode != AdditionalSecureLoginMode.DISABLED;
							String key = new String((byte[]) user.getOtpKey().getValue());
							String systemOTPCode = UtilOTP.getOTPCode(key);

							context.getAuthProvider().verifyToken(auth.getString("token"), hndlrVldtTkn -> {
								if (hndlrVldtTkn.succeeded()) {
									if (systemOTPCode.equals(otpCode.replace("-", ""))) {
										doAuthenticate(context, loginRequest, false, routingContext, user, true);
									} else {
										endLoginResponse(context, user.getId(), loginRequest, response, "failed", null,
												false, "Invalid OTP Code!", false, otpEnabled);
										return;
									}
								} else {
									HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED,
											hndlrVldtTkn.cause().getMessage());
								}
							});
						} else {
							HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED,
									hndlrGetUser.cause().getMessage());
						}
					} catch (Exception e) {
						HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
					}
				});
			}
		} catch (Exception e) {
			e.printStackTrace();

		}

	}

	private static void doAuthenticate(AuthApplication context, JsonObject loginRequest, boolean captchaRequired,
			HttpRoutingContext routingContext, User user, boolean fromOtp) {
		HttpServerResponse response = routingContext.response();
		CaptchaConfig captchaConfig = context.getAuthOptions().getCaptchaConfig();
		final AdditionalSecureLoginMode otpMode = context.getAuthOptions().getOtpConfig() == null
				? AdditionalSecureLoginMode.DISABLED
				: context.getAuthOptions().getOtpConfig().getMode();
		boolean otpEnabled = user.getOtpKey() != null && otpMode != AdditionalSecureLoginMode.DISABLED;
		try {

			generateTokenClaim(context, user, routingContext, hndlrClaim -> {
				if (hndlrClaim.succeeded()) {
					JsonObject claims = hndlrClaim.result();
					boolean otpToken = !fromOtp
							&& checkOTPGenerateToken(context, user, loginRequest.getString("otpCode"));
					claims.put("otpToken", otpToken);

					generateToken(context, claims, "wilabsAuth",
							Instant.now().plus(context.getAuthProvider().getAuthOptions().getTokenLifeTime(),
									context.getAuthProvider().getAuthOptions().getTokenLifeTimeUnit()),
							Instant.now(), hndlrGenTkn -> {
								if (hndlrGenTkn.succeeded()) {

									boolean captchaRequiredNow = captchaConfig != null
											&& captchaConfig.getMode() == AdditionalSecureLoginMode.OPTIONAL
											&& captchaConfig.getForceCaptchaWrongEntries() <= user
													.getWrongLoginAttempts().get();

									if (captchaRequired || captchaRequiredNow) {
										if (!loginRequest.containsKey("captchaId")
												|| !loginRequest.containsKey("captchaVal")) {
											endLoginResponse(context, null, loginRequest, response, "failed", null,
													true, "Captcha Required!", otpToken, false);
											return;
										}
										context.getCaptchaProvider().validateCaptcha(
												loginRequest.getString("captchaId"),
												loginRequest.getString("captchaVal"), true, hndlrVldtCp -> {
													if (hndlrVldtCp.succeeded()) {
														if (hndlrVldtCp.result()) {
															endLoginResponse(context, user.getId(), loginRequest,
																	response, "succeeded", hndlrGenTkn.result(),
																	captchaRequired || captchaRequiredNow, null,
																	otpToken, otpEnabled);
														} else {
															endLoginResponse(context, user.getId(), loginRequest,
																	response, "failed-captcha", null, captchaRequired,
																	"Invalid Captcha!", otpToken, otpEnabled);
														}

													} else {
														endLoginResponse(context, user.getId(), loginRequest, response,
																null, null, captchaRequired,
																hndlrVldtCp.cause().getMessage(), otpToken, otpEnabled);
													}
												});
									} else {
										if (fromOtp) {
											JsonObject auth = (JsonObject) routingContext.data().get("auth");
											context.getAuthProvider().deleteOTPTokensByUserId(
													auth.getJsonObject("claim").getString("userId"), true);
										}
										endLoginResponse(context, user.getId(), loginRequest, response, "succeeded",
												hndlrGenTkn.result(), captchaRequired, null, otpToken, otpEnabled);

									}
								} else {
									endLoginResponse(context, null, loginRequest, response, null, null, captchaRequired,
											hndlrGenTkn.cause().getMessage(), false, otpEnabled);
								}
							});
				} else {
					endLoginResponse(context, null, loginRequest, response, "failed", null, captchaRequired,
							hndlrClaim.cause().getMessage(), false, otpEnabled);
				}
			});

		} catch (Exception e) {
			endLoginResponse(context, null, loginRequest, response, "failed", null, captchaRequired, e.getMessage(),
					false, otpEnabled);
		}
	}

	private static void generateTokenClaim(AuthApplication context, User user, HttpRoutingContext routingContext,
			Handler<AsyncResult<JsonObject>> handler) {
		JsonObject claims = new JsonObject();
		claims.put("userId", user.getId());
		claims.put("userName", user.getUserName());
		claims.put("userLang", user.getLang());
		claims.put("permissions", user.getPermissions());
		if (routingContext.request().headers().contains("org-user-agent")) {
			claims.put("User-Agent", routingContext.request().getHeader("org-user-agent"));
		} else {
			claims.put("User-Agent", routingContext.request().getHeader("User-Agent"));
		}
		claims.put("clientHost", routingContext.request().connection().localAddress().host());
		claims.put("clientPort", routingContext.request().connection().localAddress().port());
		claims.put("requestUrl", routingContext.request().uri());
		claims.put("requestMethod", routingContext.request().method());

		if (context.getAuthOptions().getOtpConfig() != null) {
			claims.getJsonArray("permissions").streamAsJsonObject().toList();
			if (claims.getJsonArray("permissions") == null || !claims.getJsonArray("permissions").streamAsJsonObject()
					.anyMatch(p -> p.getString("value").equals(context.getEndPointConfig().getRootPath() + "/otp/*"))) {
				claims.getJsonArray("permissions").add(new JsonObject().put("type", "PATH").put("value",
						context.getEndPointConfig().getRootPath() + "/otp/*"));
			}
		}

		if (context.getAuthApplicationSPI() == null) {
			handler.handle(Future.succeededFuture(claims));
		} else {
			context.getAuthApplicationSPI().tokenClaimGenerated(claims, user, hndlrSpi -> {
				if (hndlrSpi.succeeded()) {
					handler.handle(Future.succeededFuture(hndlrSpi.result()));
				} else {
					handler.handle(Future.failedFuture(hndlrSpi.cause()));
				}
			});
		}

	}

	private static void generateToken(AuthApplication context, JsonObject claims, String string, Instant plus,
			Instant now, Handler<AsyncResult<Token>> handler) {

		context.getAuthProvider().generateToken(claims, "wilabsAuth",
				Instant.now().plus(context.getAuthProvider().getAuthOptions().getTokenLifeTime(),
						context.getAuthProvider().getAuthOptions().getTokenLifeTimeUnit()),
				Instant.now(), hndlrGenTkn -> {
					if (hndlrGenTkn.succeeded()) {
						if (context.getAuthApplicationSPI() != null) {
							context.getAuthApplicationSPI().tokenGenerated(hndlrGenTkn.result(), hndlrCallSPI -> {
								if (hndlrCallSPI.succeeded()) {
									handler.handle(Future.succeededFuture(hndlrCallSPI.result()));
								} else {
									handler.handle(Future.failedFuture(hndlrCallSPI.cause()));
								}
							});
						} else {
							handler.handle(Future.succeededFuture(hndlrGenTkn.result()));
						}
					} else {
						handler.handle(Future.failedFuture(hndlrGenTkn.cause()));
					}
				});
	}

	private static boolean checkOTPGenerateToken(AuthApplication context, User user, String otpCode) {
		if (context.getAuthOptions().getOtpConfig().getMode() == AdditionalSecureLoginMode.DISABLED) {
			return false;
		}
		boolean otpToken = context.getAuthOptions().getOtpConfig() != null
				&& ((context.getAuthOptions().getOtpConfig().getMode() == AdditionalSecureLoginMode.REQUIRED
						&& user.getOtpKey() == null) || user.getOtpKey() != null);
		otpToken = otpToken || (user.getOtpKey() != null && otpCode == null);
		return otpToken;
	}

	/**
	 * Writes the terminal login response with the status, token information and applicable second-factor details.
	 *
	 * @param context authentication application context
	 * @param userId authenticated user identifier when available
	 * @param loginRequest input submitted for authentication
	 * @param response outgoing HTTP response
	 * @param status authentication result status
	 * @param token issued authentication token when present
	 * @param captchaRequired whether the client must solve a CAPTCHA
	 * @param cause failure information when available
	 * @param otpToken token used by the one-time-code flow when present
	 * @param twoFAEnabled whether the user has a second factor enabled
	 */
	public static void endLoginResponse(AuthApplication context, String userId, JsonObject loginRequest,
			HttpServerResponse response, String status, Token token, boolean captchaRequired, String cause,
			boolean otpToken, boolean twoFAEnabled) {
		try {
			if (status == null) {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
				return;
			}
			JsonObject jsonObjectResult = new JsonObject();
			jsonObjectResult.put("status", status);
			if (token != null) {
				jsonObjectResult.put("token", token.getToken());
			}

			if (status.equals("failed")) {
				jsonObjectResult.put("captchaRequired", captchaRequired);
			}

			if (otpToken) {
				jsonObjectResult.put("otpToken", otpToken);
			}

			if (cause != null) {
				jsonObjectResult.put("cause", cause);
			}

			jsonObjectResult.put("twoFAEnabled", twoFAEnabled);

			if (status.equals("succeeded")) {

				if (context.getAuthApplicationSPI() != null) {
					context.getAuthApplicationSPI().loginAttemptSucceeded(userId, token, captchaRequired, hndlrSPI -> {
						if (hndlrSPI.succeeded()) {
							jsonObjectResult.put("id", token.getId());
							HttpUtil.endResponse(response, HttpResponseStatus.OK, jsonObjectResult);
						} else {
							context.getAuthProvider().deleteToken(token.getId(), true);
							HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED,
									hndlrSPI.cause().getMessage());
						}
					});
				} else {
					jsonObjectResult.put("id", WiUUID.timeBasedUUID().toString());
					HttpUtil.endResponse(response, HttpResponseStatus.OK, jsonObjectResult);
				}

			} else if (status.equals("failed") || status.equals("failed-captcha")) {

				if (context.getAuthApplicationSPI() != null) {
					context.getAuthApplicationSPI().loginAttemptFailed(loginRequest, jsonObjectResult,
							new Throwable(cause), hndlrSPI -> {
								if (hndlrSPI.succeeded()) {
									HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, jsonObjectResult);
								} else {
									hndlrSPI.cause().printStackTrace();
									HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,
											hndlrSPI.cause().getMessage());
								}
							});

				} else {
					HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, jsonObjectResult);
				}

			}
		} catch (Exception e) {
			e.printStackTrace();
		}

	}

	/**
	 * Processes the authentication request and writes its login outcome to the response.
	 *
	 * @param context authentication application context
	 * @param routingContext current login request and response
	 * @param otpCode one-time code supplied during the login flow
	 */
	public static void doLogin(AuthContext context, HttpRoutingContext routingContext, String otpCode) {
		if (context == null) {
			HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR,
					"AuthContext not available");
			return;
		}
		// If we have a full AuthApplication, reuse existing rich flow.
		if (context instanceof AuthApplication aa) {
			doLogin(aa, routingContext, otpCode);
			return;
		}
		// Minimal embedded-auth login flow using AuthContext only.
		doLoginEmbedded(context, routingContext, otpCode);
	}

	private static void doLoginEmbedded(AuthContext context, HttpRoutingContext routingContext, String otpCode) {
		try {
			HttpServerResponse response = routingContext.response();
			CaptchaConfig captchaConfig = context.getAuthOptions() != null ? context.getAuthOptions().getCaptchaConfig() : null;
			JsonObject loginRequest = routingContext.getBodyAsJsonObject();
			final boolean captchaRequired = captchaConfig != null
					&& captchaConfig.getMode() == AdditionalSecureLoginMode.REQUIRED;
			final AdditionalSecureLoginMode otpMode = context.getAuthOptions() != null && context.getAuthOptions().getOtpConfig() != null
					? context.getAuthOptions().getOtpConfig().getMode()
					: AdditionalSecureLoginMode.DISABLED;

			if (otpCode == null) {
				boolean validateJson = loginRequest != null && loginRequest.containsKey("userName")
						&& loginRequest.containsKey("password");
				if (!validateJson) {
					HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST,
							"The request body must be a JSON object which is included userName and password");
					return;
				}

				if (captchaRequired
						&& (!loginRequest.containsKey("captchaId") || !loginRequest.containsKey("captchaVal"))) {
					endLoginResponse(context, null, loginRequest, response, "failed", null, captchaRequired,
							"Captcha Required!", false, false);
					return;
				}

				context.getAuthProvider().authenticate(loginRequest.getString("userName"),
						loginRequest.getString("password"), handlerAuthenticate -> {
						User user = handlerAuthenticate.result();
						if (handlerAuthenticate.succeeded()) {
							// replicate doAuthenticate in a minimal way
							boolean otpEnabled = user != null && user.getOtpKey() != null && otpMode != AdditionalSecureLoginMode.DISABLED;
							if (user == null) {
								endLoginResponse(context, null, loginRequest, response, "failed", null, captchaRequired,
										handlerAuthenticate.cause() != null ? handlerAuthenticate.cause().getMessage() : "Invalid user", false, otpEnabled);
								return;
							}

							JsonObject claims = new JsonObject();
							claims.put("userId", user.getId());
							claims.put("userName", user.getUserName());
							claims.put("userLang", user.getLang());
							claims.put("permissions", user.getPermissions());
							claims.put("User-Agent", routingContext.request().getHeader("User-Agent"));
							claims.put("clientHost", routingContext.request().connection().localAddress().host());
							claims.put("clientPort", routingContext.request().connection().localAddress().port());
							claims.put("requestUrl", routingContext.request().uri());
							claims.put("requestMethod", routingContext.request().method());

							context.getAuthProvider().generateToken(claims, "wilabsAuth",
									Instant.now().plus(context.getAuthProvider().getAuthOptions().getTokenLifeTime(),
											context.getAuthProvider().getAuthOptions().getTokenLifeTimeUnit()),
									Instant.now(), hndlrGenTkn -> {
									if (hndlrGenTkn.succeeded()) {
										Token token = hndlrGenTkn.result();
										endLoginResponse(context, user.getId(), loginRequest, response, "succeeded", token,
												captchaRequired, null, false, otpEnabled);
									} else {
										endLoginResponse(context, user.getId(), loginRequest, response, null, null,
												captchaRequired, hndlrGenTkn.cause().getMessage(), false, otpEnabled);
									}
								});

						} else {
							endLoginResponse(context, null, loginRequest, response, "failed", null, captchaRequired,
								handlerAuthenticate.cause().getMessage(), false, false);
						}
					});
			} else {
				HttpUtil.endResponse(response, HttpResponseStatus.NOT_IMPLEMENTED,
						"Embedded auth OTP flow is not implemented");
			}
		} catch (Exception e) {
			HttpUtil.endResponse(routingContext.response(), HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
		}
	}

	/**
	 * Writes the terminal login response with the status, token information and applicable second-factor details.
	 *
	 * @param context authentication application context
	 * @param userId authenticated user identifier when available
	 * @param loginRequest input submitted for authentication
	 * @param response outgoing HTTP response
	 * @param status authentication result status
	 * @param token issued authentication token when present
	 * @param captchaRequired whether the client must solve a CAPTCHA
	 * @param cause failure information when available
	 * @param otpToken token used by the one-time-code flow when present
	 * @param twoFAEnabled whether the user has a second factor enabled
	 */
	public static void endLoginResponse(AuthContext context, String userId, JsonObject loginRequest,
			HttpServerResponse response, String status, Token token, boolean captchaRequired, String cause,
			boolean otpToken, boolean twoFAEnabled) {
		// Prefer full behavior (SPI hooks) when context is a real AuthApplication
		if (context instanceof AuthApplication aa) {
			endLoginResponse(aa, userId, loginRequest, response, status, token, captchaRequired, cause, otpToken, twoFAEnabled);
			return;
		}
		try {
			if (status == null) {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
				return;
			}
			JsonObject jsonObjectResult = new JsonObject();
			jsonObjectResult.put("status", status);
			if (token != null) {
				jsonObjectResult.put("token", token.getToken());
			}
			if (status.equals("failed")) {
				jsonObjectResult.put("captchaRequired", captchaRequired);
			}
			if (otpToken) {
				jsonObjectResult.put("otpToken", otpToken);
			}
			if (cause != null) {
				jsonObjectResult.put("cause", cause);
			}
			jsonObjectResult.put("twoFAEnabled", twoFAEnabled);

			if (status.equals("succeeded")) {
				jsonObjectResult.put("id", WiUUID.timeBasedUUID().toString());
				HttpUtil.endResponse(response, HttpResponseStatus.OK, jsonObjectResult);
			} else if (status.equals("failed") || status.equals("failed-captcha")) {
				HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, jsonObjectResult);
			}
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

}