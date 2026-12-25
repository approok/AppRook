package com.approok.web;

import com.approok.web.config.HttpSecurityConfig;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map.Entry;
import java.util.stream.Collectors;

import org.apache.commons.net.util.SubnetUtils;

import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntryValue;
import com.approok.core.type.AccessEntryType;
import com.approok.core.type.AuthType;
import com.approok.core.utils.Nodes;
import com.approok.security.Token;
import com.approok.security.type.AuthorityType;
import com.approok.web.app.AbstractWebApplication;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.route.HttpRoute;

import io.netty.handler.codec.http.HttpHeaderNames;

/**
 * Authorization helper for web applications. It evaluates endpoint access entries and route
 * authorities using the configured application context. Route decisions are returned through a callback.
 */
public class WebSecurity {

	/** Creates a web security with default field values. */
	public WebSecurity() {
	}

	private WiApplication context;

	/**
	 * Creates the helper for a hosting application.
	 *
	 * @param context application supplying endpoint and authentication services
	 * @return new helper bound to the application
	 */
	public static WebSecurity create(WiApplication context) {

		WebSecurity webSecurity = new WebSecurity();
		webSecurity.setContext(context);
		return webSecurity;
	}

	/**
	 * Evaluates the web application's endpoint access entries. Host comparisons use the connection's
	 * local address. Denied requests receive an HTTP response.
	 *
	 * @param routingContext request and response to evaluate
	 * @param triggerRouter whether to continue routing with {@link HttpRoutingContext#next()} on success
	 */
	public void checkEndPointAccessPermission(HttpRoutingContext routingContext, boolean triggerRouter) {

		HttpServerResponse response = routingContext.response();
		HttpRequest request = routingContext.request();
		if (getContext() instanceof AbstractWebApplication wa) {
			try {

				List<AccessEntryValue> accessEntries = wa.getEndPointConfig().getAccessEntry().getValues();
				boolean authCheck = false;
				String requestHost = request.connection().localAddress().host().equals("localhost") ? "127.0.0.1"
						: request.connection().localAddress().host();
				authCheck = accessEntries.stream().filter(p -> p.getAccessEntryType() == AccessEntryType.ANY)
						.collect(Collectors.counting()) > 0;

				if (!authCheck) {
					List<AccessEntryValue> subnets = accessEntries.stream()
							.filter(p -> p.getAccessEntryType() == AccessEntryType.SUBNET).collect(Collectors.toList());
					for (AccessEntryValue accessEntryValue : subnets) {
						SubnetUtils utils = new SubnetUtils(accessEntryValue.getSubNet());
						authCheck = Arrays.asList(utils.getInfo().getAllAddresses()).contains(requestHost);
						if (authCheck) {
							break;
						}
					}
				}

				if (!authCheck) {
					authCheck = accessEntries.stream().anyMatch(p -> p.getAccessEntryType() == AccessEntryType.HOST
							&& requestHost.equals(p.getHost().equals("localhost") ? "127.0.0.1" : p.getHost()));

				}

				if (!authCheck) {

					for (AccessEntryValue entryValue : accessEntries) {

						if (entryValue.getAccessEntryType() == AccessEntryType.NODE_NAME) {

							String entryName = new String(entryValue.getNodeName());

							List<Entry<String, ClusterNode>> nodes = Nodes.filter(getContext(),
									p -> p.getValue().getName().equals(entryName));

							for (int i = 0; i < nodes.size(); i++) {
								JsonObject entryValueEndPointConfig = nodes.get(i).getValue().getParsedEndPointConfig();
								if (entryValueEndPointConfig == null) {
									continue;
								}
								authCheck = requestHost.equals(entryValueEndPointConfig.getString("host"));

								if (authCheck) {
									break;
								}

								for (String address : nodes.get(i).getValue().addresses()) {
									authCheck = requestHost.equals(address)
											|| entryValueEndPointConfig.getString("host").equals(address);
									if (authCheck) {
										break;
									}
								}
								if (authCheck) {
									break;
								}
							}
							if (authCheck) {
								break;
							}
						}
					}
				}

				if (!authCheck) {
					HttpUtil.denyAction(response,
							"You are not authorized to perform this operation! (Unauthorized access point)");
					return;
				}

				if (triggerRouter) {
					routingContext.next();
				}

			} catch (Exception e) {
				e.printStackTrace();
				HttpUtil.denyAction(response, "You are not authorized to perform this operation! (Error)");
			}
		} else {
			routingContext.next();
		}

	}

	/**
	 * Same as {@link #checkEndPointAccessPermission(HttpRoutingContext, boolean)}
	 * but the triggerRouter set true
	 *
	 * @param routingContext routing context for this operation
	 */
	public void checkEndPointAccessPermission(HttpRoutingContext routingContext) {
		checkEndPointAccessPermission(routingContext, true);
	}

	/**
	 * Evaluates the route's authority requirements for the request and reports the authorization result.
	 *
	 * @param route matched route with authority requirements
	 * @param request current inbound request
	 * @param handler receives the authorization data or a reported failure
	 */
	public void checkAccessAuthority(HttpRoute route, HttpRequest request, Handler<AsyncResult<JsonObject>> handler) {
		if (getContext() instanceof AbstractWebApplication wa) {
			checkAuthority(wa.getEndPointConfig().getHttpSecurityConfig(), route, request, handler,
					() -> new JsonArray().add(request.connection().localAddress().host())
							.add(request.headers().get(HttpHeaderNames.VIA)));
		} else {
			handler.handle(Future.succeededFuture(new JsonObject().put("status", "succeeded")));
		}
	}

	/**
	 * Checks a protected route against the security settings of its owning HTTP listener.
	 *
	 * @param security the listener's security configuration
	 * @param route the HTTP route and its policy
	 * @param request the incoming HTTP request
	 * @param handler the callback to invoke for this operation
	 */
	public void checkListenerAuthority(HttpSecurityConfig security, HttpRoute route,
			HttpRequest request, Handler<AsyncResult<JsonObject>> handler) {
		checkAuthority(security, route, request, handler,
				() -> new JsonArray().add(request.connection().remoteAddress().host()));
	}

	private void checkAuthority(HttpSecurityConfig security, HttpRoute route, HttpRequest request,
			Handler<AsyncResult<JsonObject>> handler, java.util.function.Supplier<JsonArray> clientHosts) {
		try {
			if (route.authorities().trim().equalsIgnoreCase(AuthorityType.ANY.value)) {
				handler.handle(Future.succeededFuture());
				return;
			}
			String token = null;
			if (security.getAuthType() == AuthType.TOKEN) {
				if (request.headers().contains("token")) {
					token = request.headers().get("token");
				} else {
					if (request.headers().contains(HttpHeaderNames.AUTHORIZATION)) {
						token = request.headers().get("Authorization")
								.replace(HttpRequest.HTTP_BEARER_TOKEN_AUTH_PREFIX, "");
					} else {
						handler.handle(Future.failedFuture("Authentication failed"));
						return;
					}
				}
			}

			if (security.getAuthType() == AuthType.BASIC) {
				if (getContext() instanceof AbstractWebApplication wa && wa.getBasicAuthProvider() != null)
					checkBasicAccess(wa, route, request, handler);
				else handler.handle(Future.failedFuture("Basic authentication provider unavailable"));
			} else {
				if (token != null) {
					token = token.replace(HttpRequest.HTTP_BEARER_TOKEN_AUTH_PREFIX, "");
					final String finalToken = token;
					String address = security.getAuthTokenValidationAnnounceAddress();
					var bus = getContext().eventBus();
					if (!bus.matchesSessionAddress(address)) {
						handler.handle(Future.failedFuture("Session validation address mismatch"));
						return;
					}
					bus.request(
							address,
							new JsonObject().put("token", token)
								.put("clientHost", clientHosts.get())
									.put("User-Agent", request.headers().get("User-Agent"))
									.put("path", request.uri()),
							replyHandler -> {
								JsonObject responseJson = new JsonObject();
								if (replyHandler.succeeded()) {
									Token tokenObj = null;
									JsonObject tokenClaim = null;
									try {
										JsonObject response =replyHandler.getPayload().toJsonObject();
										tokenObj = Token.fromJson(response);
										if (tokenObj.isValid()) {
											Buffer.buffer(tokenObj.getClaim());
											tokenClaim = new JsonObject(Buffer.buffer(tokenObj.getClaim()));
											responseJson.put("status", "succeeded");
											responseJson.put("claim", tokenClaim);
											responseJson.put("raw", finalToken);
											responseJson.put("token", tokenObj);
										} else {
											responseJson.put("status", "failed");
											responseJson.put("raw", finalToken);
											responseJson.put("token", tokenObj);
											handler.handle(Future.succeededFuture(responseJson));
											return;
										}

										JsonArray permissions = tokenClaim.getJsonArray("permissions");

										testUserPermissions(route,request, permissions, hndlrTestPrm -> {
											if (hndlrTestPrm.succeeded()) {
												handler.handle(Future.succeededFuture(responseJson));
											} else {
												handler.handle(Future.failedFuture(hndlrTestPrm.cause()));
											}
										});
									} catch (Exception e) {
										handler.handle(Future.failedFuture(e.getMessage()));
										return;
									}

								} else {
									handler.handle(Future.failedFuture(replyHandler.cause()));
								}

							});

				} else {
					handler.handle(Future.failedFuture("Token required"));
				}
			}

		} catch (Exception e) {
			handler.handle(Future.failedFuture(e.getMessage()));
		}
	}

	private void checkBasicAccess(AbstractWebApplication app, HttpRoute route, HttpRequest request,
			Handler<AsyncResult<JsonObject>> handler) {
		String authorization = request.headers().get(HttpHeaderNames.AUTHORIZATION);
		String prefix = HttpRequest.HTTP_BASIC_AUTH_PREFIX;
		if (authorization == null || !authorization.regionMatches(true, 0, prefix, 0, prefix.length())) {
			handler.handle(Future.failedFuture("Authentication failed"));
			return;
		}
		String credentials;
		try {
			credentials = new String(Base64.getDecoder().decode(authorization.substring(prefix.length())),
					StandardCharsets.UTF_8);
		} catch (IllegalArgumentException malformed) {
			handler.handle(Future.failedFuture("Authentication failed"));
			return;
		}
		int separator = credentials.indexOf(':');
		if (separator <= 0) {
			handler.handle(Future.failedFuture("Authentication failed"));
			return;
		}
		app.getBasicAuthProvider().authenticate(credentials.substring(0, separator),
				credentials.substring(separator + 1), authenticated -> {
					if (authenticated.failed()) {
						handler.handle(Future.failedFuture("Authentication failed"));
						return;
					}
					JsonArray permissions = authenticated.result().getPermissions();
					testUserPermissions(route, request, permissions, allowed -> {
						if (allowed.failed()) {
							handler.handle(Future.failedFuture(allowed.cause()));
							return;
						}
						handler.handle(Future.succeededFuture(
								new JsonObject().put("status", "succeeded").put("user", permissions)));
					});
				});
	}

	private void testUserPermissions(HttpRoute route,HttpRequest request, JsonArray permissions, Handler<AsyncResult<Boolean>> handler) {
		String[] authorities = route.authorities().split(",");
		boolean isAuthorized = false;
		for (String auth : authorities) {

			if (auth.split(":").length > 1) {
				if (auth.equalsIgnoreCase(AuthorityType.RUNTIME.value)) {
					handler.handle(Future.succeededFuture(true));
					isAuthorized = true;
					break;
				}

				if (permissions != null && auth.split(":")[0].equalsIgnoreCase(AuthorityType.ROLE.value)) {
					isAuthorized = permissions.streamAsJsonObject()
							.filter(pr -> pr.getString("type").equalsIgnoreCase(AuthorityType.ROLE.value)
									&& pr.getString("value").equalsIgnoreCase(auth.split(":")[1]))
							.collect(Collectors.counting()) > 0;
				}
				if (permissions != null && auth.split(":")[0].equalsIgnoreCase(AuthorityType.SPECIFIC.value)) {

					isAuthorized = permissions.streamAsJsonObject()
							.filter(pr -> pr.getString("type").equalsIgnoreCase(AuthorityType.SPECIFIC.value)
									&& pr.getString("value").equalsIgnoreCase(auth.split(":")[1]))
							.collect(Collectors.counting()) > 0;

				}

			} else {
				if (permissions != null && auth.trim().equalsIgnoreCase(AuthorityType.PATH.value)) {
					String checkPath = request.uri().replace("/", "");
					isAuthorized = permissions.streamAsJsonObject()
							.filter(pr -> pr.getString("type").equalsIgnoreCase(AuthorityType.PATH.value))
							.filter(pr -> pr.getString("value").replace("/", "").equals(checkPath)
									|| (pr.getString("value").endsWith("*") && checkPath
											.startsWith(pr.getString("value").replace("/", "").replace("*", ""))))
							.collect(Collectors.counting()) > 0;
				}

			}

			if (isAuthorized) {
				handler.handle(Future.succeededFuture(isAuthorized));
				break;
			}
		}
		if (!isAuthorized) {
			handler.handle(
					Future.failedFuture("You are not authorized to perform this operation! (Unauthorized access)"));
			return;
		}
	}

	/** {@return the hosting AppRook context} */
	public WiApplication getContext() {
		return context;
	}

	/**
	 * Sets the hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public void setContext(WiApplication context) {
		this.context = context;
	}

}
