package com.approok.auth;

import java.util.Base64;
import java.util.stream.Collectors;

import com.auth0.jwt.exceptions.InvalidClaimException;
import com.auth0.jwt.exceptions.JWTVerificationException;
import com.auth0.jwt.exceptions.TokenExpiredException;
import com.approok.auth.lib.UtilAuth;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;

import com.approok.security.AuthOptions;
import com.approok.security.Token;
import com.approok.security.AuthContext;
import com.approok.security.captcha.CaptchaConfig;
import com.approok.security.type.AdditionalSecureLoginMode;
import com.approok.security.user.UserRepository;
import com.approok.web.AbstractController;
import com.approok.web.HttpMethod;
import com.approok.web.HttpUtil;
import com.approok.web.Service;
import com.approok.web.ServiceMethod;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;

import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Handles HTTP login, token verification and client-facing challenge requests.
 * @author muharrem ugurelli
 */
@Service(rootPath = "", version = "5.9.2")
public class ControllerAuth extends AbstractController {

	/** Creates a controller auth with default field values. */
	public ControllerAuth() {
	}

	private AuthContext authContext() {
		return AuthContextResolver.resolve(super.application());
	}

	private AuthApplication authApplicationOrNull() {
		return super.application() instanceof AuthApplication aa ? aa : null;
	}

	/**
	 * Processes a login request through the application's configured credential flow.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "login")
	public void login(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();
		try {
			AuthContext ctx = authContext();
			if (ctx == null || ctx.getAuthOptions() == null) {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, "AuthContext not available");
				return;
			}
			CaptchaConfig captchaConfig = ctx.getAuthOptions().getCaptchaConfig();
			JsonObject loginRequest = routingContext.getBodyAsJsonObject();

			final boolean captchaRequired = captchaConfig != null
					&& captchaConfig.getMode() == AdditionalSecureLoginMode.REQUIRED;

			if (captchaRequired) {
				ctx.getCaptchaProvider().validateCaptcha(loginRequest.getString("captchaId", ""),
						loginRequest.getString("captchaVal", ""), false, hndlrVldtCp -> {
						if (hndlrVldtCp.succeeded()) {
							if (hndlrVldtCp.result()) {
								UtilAuth.doLogin(ctx, routingContext, null);
							} else {
								UtilAuth.endLoginResponse(ctx, null, loginRequest, response, "failed-captcha", null,
										captchaRequired, "Invalid Captcha!", false, false);
							}

						} else {
							UtilAuth.endLoginResponse(ctx, null, loginRequest, response, null, null, captchaRequired,
									hndlrVldtCp.cause().getMessage(), false, false);
						}
					});
			} else {
				UtilAuth.doLogin(ctx, routingContext, null);
			}

		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			AuthContext ctx = authContext();
			if (ctx != null) {
				UtilAuth.endLoginResponse(ctx, null, null, response, null, null, false, e.getMessage(), false, false);
			} else {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
			}
		}

	}

	/**
	 * Validates the supplied token and completes the HTTP response.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "verifyToken")
	public void verifyToken(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();

		try {
			JsonObject verifyRequest = routingContext.getBodyAsJsonObject();

			if (verifyRequest != null) {
				boolean validateJson = verifyRequest.containsKey("token");
				if (!validateJson) {
					HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
				} else {

					try {

						com.approok.security.AuthContext ctx = authContext();
						if (ctx == null || ctx.getAuthProvider() == null) {
							HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, "AuthContext not available");
							return;
						}
						ctx.getAuthProvider().verifyToken(verifyRequest.getString("token"), handlerVerifyToken -> {
							if (handlerVerifyToken.succeeded()) {
								try {
									Token token = handlerVerifyToken.result();
									AuthApplication aa = authApplicationOrNull();
									if (aa != null && aa.getAuthApplicationSPI() != null) {
										aa.validateWithSpi(token, hndlrSpiVld -> {
											if (hndlrSpiVld.succeeded()) {
												sendTokenValidateResponse(hndlrSpiVld.result(),
														response);
											} else {
												JsonObject jsonObjectResult = new JsonObject();
												jsonObjectResult.put("status", "failed");
												jsonObjectResult.put("cause",
														hndlrSpiVld.cause().getMessage());
												HttpUtil.endResponse(response,
														HttpResponseStatus.UNAUTHORIZED,
														jsonObjectResult);
											}
										});
									} else {
										sendTokenValidateResponse(token, response);
									}

								} catch (Exception e) {
									e.printStackTrace();
									HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,
											e.getMessage());
								}

							} else {
								JsonObject jsonObjectResult = new JsonObject();
								jsonObjectResult.put("error", handlerVerifyToken.cause().getMessage());
								if (handlerVerifyToken.cause() instanceof TokenExpiredException) {
									jsonObjectResult.put("expired", true);
								}
								if (handlerVerifyToken.cause() instanceof InvalidClaimException) {
									jsonObjectResult.put("invalidClaim", true);
								}
								HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,
										jsonObjectResult.toString());
							}
						});
					} catch (Exception e) {
						e.printStackTrace();
						HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,e.getMessage());

					}
				}
			} else {
				HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
			}
		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			e.printStackTrace();
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,e.getMessage());
		}
	}

	/**
	 * Processes supported updates to the token's application claims.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "changeTokenClaim")
	public void changeTokenClaim(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();

		try {
			JsonObject verifyRequest = routingContext.getBodyAsJsonObject();
			if (verifyRequest != null) {
				boolean validateJson = verifyRequest.containsKey("token");
				boolean validateClaim = verifyRequest.containsKey("claim");
				if (!validateJson || !validateClaim) {
					HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST,
							"<token> and <claim> must be send in the body objet");
				} else {
					com.approok.security.AuthContext ctx = authContext();
					if (ctx == null || ctx.getAuthProvider() == null) {
						HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, "AuthContext not available");
						return;
					}
					ctx.getAuthProvider().updateTokenClaim(
							verifyRequest.getString("token"), verifyRequest.getJsonObject("claim"), null, null,
							hndlrUpdt -> {
								if (hndlrUpdt.succeeded()) {
									sendTokenValidateResponse(hndlrUpdt.result(), response);
								} else {
									JsonObject jsonObjectResult = new JsonObject();
									jsonObjectResult.put("error", hndlrUpdt.cause().getMessage());
									if (hndlrUpdt.cause() instanceof TokenExpiredException) {
										jsonObjectResult.put("expired", true);
									}
									if (hndlrUpdt.cause() instanceof InvalidClaimException) {
										jsonObjectResult.put("invalidClaim", true);
									}
									HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,
											jsonObjectResult.toString());
								}
							});

				}
			}
		} catch (Exception e) {
			e.printStackTrace();
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
		}
	}

	private void sendTokenValidateResponse(Token token, HttpServerResponse response) {
		try {
			JsonObject jsonObjectResult = new JsonObject();
			if (token.isValid()) {
				jsonObjectResult.put("status", "succeeded");
				jsonObjectResult.put("userName",
						Buffer.buffer(token.getClaim()).toJsonObject().getValue("userName").toString());
				jsonObjectResult.put("userLang", token.getClaimAsJsonObject()
						.getString("userLang", application().lang().locale().toLanguageTag()).toString());
				var expiresAt = token.getExpiresAt();
				var issuedAt = token.getIssuedAt();
				jsonObjectResult.put("expiresAt", expiresAt == null ? null : expiresAt.toInstant().toString());
				jsonObjectResult.put("issuedAt", issuedAt == null ? null : issuedAt.toInstant().toString());
				jsonObjectResult.put("useCount", token.getUseCount());
				HttpUtil.endResponse(response, HttpResponseStatus.OK, jsonObjectResult);
			} else {
				jsonObjectResult.put("status", "failed");
				jsonObjectResult.put("cause", token.getExceptionMessage());
				HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, jsonObjectResult);
			}
		} catch (Exception e) {
			e.printStackTrace();
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
		}

	}

	/**
	 * Processes logout through the configured token provider.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "logout")
	public void logout(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();
		try {
			JsonObject request = routingContext.getBodyAsJsonObject();
			Object value = request == null ? null : request.getValue("token");
			if (!(value instanceof String token) || token.isBlank()) {
				HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
				return;
			}

			com.approok.security.AuthContext ctx = authContext();
			if (ctx == null || ctx.getAuthProvider() == null || ctx.getAuthOptions() == null) {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, "AuthContext not available");
				return;
			}
			if (!ctx.getAuthOptions().isManageTokens()) {
				HttpUtil.endResponse(response, HttpResponseStatus.NOT_IMPLEMENTED, "Token revocation requires manageTokens=true");
				return;
			}

			ctx.getAuthProvider().revokeToken(token, result -> {
				if (result.succeeded()) {
					HttpUtil.endResponse(response, HttpResponseStatus.NO_CONTENT);
				} else if (result.cause() instanceof JWTVerificationException) {
					HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, "Invalid token");
				} else {
					HttpUtil.endResponse(response, HttpResponseStatus.SERVICE_UNAVAILABLE, "Token revocation unavailable");
				}
			});
		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
		}
	}

	/**
	 * Handles an HTTP request to encrypt the submitted value with the configured cipher.
	 *
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "encryptData", authorities = "runtime")
	public void encryptData(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();

		try {

			JsonArray permissions = ((JsonObject) routingContext.data().get("auth")).getJsonObject("token")
					.getJsonObject("claim").getJsonArray("permissions");

			com.approok.security.AuthContext ctx = authContext();
			if (ctx == null || ctx.getCipherOptions() == null || ctx.getCipher() == null) {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, "AuthContext not available");
				return;
			}
			boolean isAuthorized = permissions.stream()
					.filter(pr -> ((JsonObject) pr).getString("value")
							.equalsIgnoreCase(ctx.getCipherOptions().getRestAPIPermission()))
					.collect(Collectors.counting()) > 0;

			if (!isAuthorized) {
				HttpUtil.denyAction(response);
				return;
			}

			String requestData = routingContext.getBodyAsJsonObject().getString("data");
			byte[] result = ctx.getCipher().encryptWithCertificate(requestData.getBytes("UTF-8"));

			HttpUtil.endResponse(response, HttpResponseStatus.OK, Base64.getEncoder().encodeToString(result));

		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
		}
	}

	/**
	 * Handles an HTTP request to decrypt the submitted value with the configured cipher.
	 *
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "decryptData")
	public void decryptData(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();

		try {

			String requestData = routingContext.getBodyAsString();
			com.approok.security.AuthContext ctx = authContext();
			if (ctx == null || ctx.getCipher() == null) {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, "AuthContext not available");
				return;
			}
			byte[] result = ctx.getCipher().decryptWithCertificate(Base64.getDecoder().decode(requestData));

			HttpUtil.endResponse(response, HttpResponseStatus.OK, new String(result, "UTF-8"));

		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
		}

	}

	/**
	 * Creates a challenge and sends the client-facing result.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "getCaptcha")
	public void getCaptcha(HttpRoutingContext routingContext) {
		HttpServerResponse response = routingContext.response();
		try {
			com.approok.security.AuthContext ctx = authContext();
			if (ctx == null || ctx.getAuthOptions() == null || ctx.getCaptchaProvider() == null) {
				HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, "AuthContext not available");
				return;
			}
			CaptchaConfig captchaConfig = ctx.getAuthOptions().getCaptchaConfig();

			if (captchaConfig != null) {
				ctx.getCaptchaProvider().createCaptcha(captchaConfig.getCaptchaLenth(), hndlrCrt -> {
					if (hndlrCrt.succeeded()) {
						JsonObject result = hndlrCrt.result().toJsonObject();
						result.remove("val");
						HttpUtil.endResponse(response, HttpResponseStatus.OK, result);
					} else {
						HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED, hndlrCrt.cause().getMessage());
					}
				});
			} else {
				HttpUtil.endResponse(response, HttpResponseStatus.NOT_ACCEPTABLE);
			}
		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR);
		}
	}

	/**
	 * Checks the challenge answer supplied in the request.
	 * @param routingContext current request and response
	 */
	@ServiceMethod(method = HttpMethod.POST, path = "validateCaptcha")
	public void validateCaptcha(HttpRoutingContext routingContext) {

		HttpServerResponse response = routingContext.response();

		try {
			JsonObject requestBody = routingContext.getBodyAsJsonObject();
			boolean validateJson = requestBody.containsKey("captchaId") && requestBody.containsKey("val");

			if (!validateJson) {
				HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
			} else {
				AuthContext ctx = AuthContextResolver.resolve(super.application());
				if (ctx == null || ctx.getCaptchaProvider() == null) {
					HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,
							"AuthContext not available");
					return;
				}
				ctx.getCaptchaProvider().validateCaptcha(
						requestBody.getString("captchaId"), requestBody.getString("val"), false, hndlrVld -> {
							if (hndlrVld.succeeded()) {
								if (hndlrVld.result()) {
									HttpUtil.endResponse(response, HttpResponseStatus.OK,
											new JsonObject().put("status", "succeeded"));
								} else {
									HttpUtil.endResponse(response, HttpResponseStatus.UNAUTHORIZED,
											new JsonObject().put("status", "failed"));
								}

							} else {
								HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR,
										hndlrVld.cause().getMessage());
							}
						});
			}

		} catch (JsonDecodeException e) {
			HttpUtil.endResponse(response, HttpResponseStatus.BAD_REQUEST);
		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
		}
	}

}
