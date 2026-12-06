package com.approok.web.http.discoveryV2;

import java.net.URL;
import java.util.concurrent.TimeUnit;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.DefaultHttpResponseBodyHandler;
import com.approok.web.http.HttpHeaderValues;
import com.approok.web.http.client.HttpClient;
import com.approok.web.http.client.HttpClientRequest;

import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * V2 HTTP client for talking to the (single) HTTP discovery server.
 * 
 * For now this is mostly config + URL plumbing. We'll add endpoints
 * step-by-step.
 */
public class HttpDiscoveryClientV2 {

	private static final long JOIN_STATUS_TIMEOUT_MARGIN_MILLIS = 100;

	private final Context context;
	private URL discoveryURL;
	private HttpClientConfig httpClientConfig;
	private volatile io.netty.channel.EventLoopGroup clientGroup;

	/**
	 * Creates a HTTP discovery client v2 with the supplied hosting AppRook context.
	 *
	 * @param context hosting AppRook context
	 */
	public HttpDiscoveryClientV2(Context context) {
		this.context = context;
	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return context;
	}

	/** {@return the discovery URL} */
	public URL getDiscoveryURL() {
		return discoveryURL;
	}

	/**
	 * Sets the discovery URL.
	 *
	 * @param discoveryURL new discovery URL
	 */
	public void setDiscoveryURL(URL discoveryURL) {
		this.discoveryURL = discoveryURL;
	}

	/** {@return the HTTP client configuration} */
	public HttpClientConfig getHttpClientConfig() {
		return httpClientConfig;
	}

	/**
	 * Sets the HTTP client configuration.
	 *
	 * @param httpClientConfig new HTTP client configuration
	 */
	public void setHttpClientConfig(HttpClientConfig httpClientConfig) {
		this.httpClientConfig = httpClientConfig;
	}

	void useClientGroup(io.netty.channel.EventLoopGroup group) {
		clientGroup = group;
	}

	private HttpClient createClient() {
		var group = clientGroup;
		return group == null ? new HttpClient(context, httpClientConfig)
				: new HttpClient(context, httpClientConfig, group);
	}

	private String buildPath(String route) {
		String base = getDiscoveryURL() != null ? getDiscoveryURL().getPath() : null;
		if (base == null || base.isEmpty()) {
			base = "/";
		}
		// Ensure single slash between base and route
		boolean baseEndsWithSlash = base.endsWith("/");
		boolean routeStartsWithSlash = route.startsWith("/");
		if (baseEndsWithSlash && routeStartsWithSlash) {
			return base + route.substring(1);
		}
		if (!baseEndsWithSlash && !routeStartsWithSlash) {
			return base + "/" + route;
		}
		return base + route;
	}

	/**
	 * Sends the message discovery request through the configured transport.
	 *
	 * @param handler callback that receives the completion outcome
	 */
	public void sendDiscoveryRequest(Handler<AsyncResult<Void>> handler) {
		sendDiscoveryRequest(false, handler);
	}

	/**
	 * Discovery probe with optional reconnect hint.
	 *
	 * When reconnect=true, the server may apply lighter-weight behavior.
	 *
	 * @param reconnect whether reconnect is enabled
	 * @param handler callback that receives the completion outcome
	 */
	public void sendDiscoveryRequest(boolean reconnect, Handler<AsyncResult<Void>> handler) {
		final HttpClient httpClient;
		try {
			httpClient = createClient();

			HttpClientRequest discoveryRequest = httpClient.post(getDiscoveryURL().getPort(),
					getDiscoveryURL().getHost(), buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_REQUEST));

			discoveryRequest.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);

			JsonObject discoveryRequestBody = new JsonObject().put("clusterName", getContext().cluster().getName())
					.put("nodeId", getContext().id()).put("reconnect", reconnect);

			discoveryRequest.go(discoveryRequestBody).onComplete(c -> {
				try {
					if (c.succeeded()) {
						if (c.result().status().code() == HttpResponseStatus.OK.code()) {
							c.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
								@Override
								public void handle(Buffer event) {
									try {
										httpClient.close();
									} catch (Exception ignore) {
									}
									handler.handle(Future.succeededFuture());
								}
							});
						} else {
							try {
								httpClient.close();
							} catch (Exception ignore) {
							}
							handler.handle(Future.failedFuture(new Exception(c.result().toString())));
						}
					} else {
						try {
							httpClient.close();
						} catch (Exception ignore) {
						}
						handler.handle(Future.failedFuture(c.cause()));
					}
				} catch (Exception e) {
					try {
						httpClient.close();
					} catch (Exception ignore) {
					}
					handler.handle(Future.failedFuture(e));
				}
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	/**
	 * Starts join with 202+token semantics.
	 *
	 * @param joinRequest join request for this operation
	 * @param handler callback that receives the string result or a reported failure
	 */
	public void requestJoinToken(JsonArray joinRequest, Handler<AsyncResult<String>> handler) {
		final HttpClient httpClient;
		try {
			httpClient = createClient();
			HttpClientRequest req = httpClient.post(getDiscoveryURL().getPort(), getDiscoveryURL().getHost(),
					buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_JOIN_REQUEST));
			req.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);

			req.go(joinRequest).onComplete(ar -> {
				try {
					if (ar.succeeded()) {
						int code = ar.result().status().code();
						if (code == HttpResponseStatus.ACCEPTED.code() || code == HttpResponseStatus.OK.code()) {
							ar.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
								@Override
								public void handle(Buffer event) {
									try {
										JsonObject body = event != null ? event.toJsonObject() : new JsonObject();
										String token = body.getString("token");
										httpClient.close();
										if (token == null || token.isEmpty()) {
											handler.handle(Future.failedFuture(
													new IllegalStateException("No token in join response")));
										} else {
											handler.handle(Future.succeededFuture(token));
										}
									} catch (Exception e) {
										try {
											httpClient.close();
										} catch (Exception ignore) {
										}
										handler.handle(Future.failedFuture(e));
									}
								}
							});
						} else {
							httpClient.close();
							handler.handle(Future.failedFuture(new Exception(ar.result().toString())));
						}
					} else {
						try {
							httpClient.close();
						} catch (Exception ignore) {
						}
						handler.handle(Future.failedFuture(ar.cause()));
					}
				} catch (Exception e) {
					try {
						httpClient.close();
					} catch (Exception ignore) {
					}
					handler.handle(Future.failedFuture(e));
				}
			}).onFailure(e -> {
				try {
					httpClient.close();
				} catch (Exception ignore) {
				}
				handler.handle(Future.failedFuture(e));
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}

	/**
	 * Handles the supplied token for this HTTP discovery client v2.
	 *
	 * @param token token for this operation
	 * @param handler callback that receives the JSON object result or a reported failure
	 */
	public void requestJoinStatus(String token, Handler<AsyncResult<JsonObject>> handler) {
		requestJoinStatus(token, 0, handler);
	}

	private void requestJoinStatus(String token, long waitMillis, Handler<AsyncResult<JsonObject>> handler) {
		final HttpClient httpClient;
		try {
			httpClient = createClient();
			HttpClientRequest req = httpClient.post(getDiscoveryURL().getPort(), getDiscoveryURL().getHost(),
					buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_JOIN_STATUS));
			req.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
			var body = new JsonObject().put("token", token);
			if (waitMillis > 0) body.put("waitMillis", waitMillis);
			req.go(body).onComplete(response -> {
				if (response.failed()) {
					httpClient.close();
					handler.handle(Future.failedFuture(response.cause()));
					return;
				}
				int status = response.result().status().code();
				response.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
					@Override public void handle(Buffer event) {
						AsyncResult<JsonObject> result;
						try {
							JsonObject body = event == null ? new JsonObject() : event.toJsonObject();
							result = status == HttpResponseStatus.OK.code() || status == HttpResponseStatus.ACCEPTED.code()
									? Future.succeededFuture(body)
									: Future.failedFuture(body.getString("cause", "Discovery join status returned HTTP " + status));
						} catch (RuntimeException failure) {
							result = Future.failedFuture(failure);
						} finally {
							httpClient.close();
						}
						handler.handle(result);
					}
				});
			});
		} catch (Exception failure) {
			handler.handle(Future.failedFuture(failure));
		}
	}

	/**
	 * Convenience: polls joinStatus until it includes a 'result' field.
	 *
	 * @param token token for this operation
	 * @param intervalMs interval in milliseconds
	 * @param timeoutMs timeout in milliseconds
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void waitForJoinResult(String token, long intervalMs, long timeoutMs,
			Handler<AsyncResult<JsonArray>> handler) {
		waitForJoinResult(token, intervalMs, timeoutMs, 0, handler);
	}

	void waitForJoinResult(String token, long intervalMs, long timeoutMs, long supportedWaitMillis,
			Handler<AsyncResult<JsonArray>> handler) {
		long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
		long maxWait = 0;
		var config = supportedWaitMillis > 0 ? getHttpClientConfig() : null;
		if (config != null) {
			long responseTimeout = config.getResponseTimeout();
			maxWait = Math.min(supportedWaitMillis, HttpDiscoveryV2.MAX_JOIN_STATUS_WAIT_MILLIS);
			if (responseTimeout > 0) maxWait = Math.min(maxWait, responseTimeout - JOIN_STATUS_TIMEOUT_MARGIN_MILLIS);
		}
		waitForJoinResult0(token, intervalMs, deadline, Math.max(0, maxWait), handler);
	}

	private void waitForJoinResult0(String token, long intervalMs, long deadline, long maxWait,
			Handler<AsyncResult<JsonArray>> handler) {
		long requestedAt = System.nanoTime();
		long remainingBeforeRequest = deadline - requestedAt;
		if (remainingBeforeRequest <= 0) {
			handler.handle(Future.failedFuture("Join status timeout"));
			return;
		}
		long waitMillis = Math.min(maxWait, Math.max(0,
				TimeUnit.NANOSECONDS.toMillis(remainingBeforeRequest) - JOIN_STATUS_TIMEOUT_MARGIN_MILLIS));
		Handler<AsyncResult<JsonObject>> statusReceived = status -> {
			if (status.failed()) {
				handler.handle(Future.failedFuture(status.cause()));
				return;
			}
			long receivedAt = System.nanoTime();
			long remaining = deadline - receivedAt;
			if (remaining <= 0) {
				handler.handle(Future.failedFuture("Join status timeout"));
				return;
			}
			JsonArray members;
			try {
				members = status.result().getJsonArray("result");
			} catch (RuntimeException failure) {
				handler.handle(Future.failedFuture(failure));
				return;
			}
			if (members != null) {
				handler.handle(Future.succeededFuture(members));
				return;
			}
			boolean waited = waitMillis > 0 && Boolean.TRUE.equals(status.result().getValue("waited"));
			long delay = intervalMs;
			if (waited) {
				// A hold clipped by the HTTP timeout must not increase request frequency.
				long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(receivedAt - requestedAt);
				delay = Math.max(1, intervalMs - elapsedMillis);
			}
			long retryDelay = Math.min(delay, Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
			try {
				Runnable retry = () -> waitForJoinResult0(token, intervalMs, deadline, maxWait, handler);
				var group = clientGroup;
				if (group == null) getContext().timer(ignored -> retry.run(), retryDelay);
				else group.schedule(retry, retryDelay, TimeUnit.MILLISECONDS);
			} catch (java.util.concurrent.RejectedExecutionException stopped) {
				handler.handle(Future.failedFuture(stopped));
			}
		};
		if (waitMillis > 0) requestJoinStatus(token, waitMillis, statusReceived);
		else requestJoinStatus(token, statusReceived);
	}

	// Legacy method kept for now (will be removed after migration)
	/**
	 * Sends the message join request through the configured transport.
	 *
	 * @param joinRequest join request for this operation
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void sendJoinRequest(JsonArray joinRequest, Handler<AsyncResult<JsonArray>> handler) {
		requestJoinToken(joinRequest, ar -> {
			if (ar.failed()) {
				handler.handle(Future.failedFuture(ar.cause()));
				return;
			}
			waitForJoinResult(ar.result(), 1000, 60000, handler);
		});
	}

	/**
	 * Sends the message node left through the configured transport.
	 *
	 * @param leftNodeId left node ID for this operation
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void sendNodeLeft(String leftNodeId, Handler<AsyncResult<JsonArray>> handler) {
		handler.handle(Future
				.failedFuture(new UnsupportedOperationException("HttpDiscoveryClientV2.sendNodeLeft not implemented")));
	}

	/**
	 * Sends the message heartbeat through the configured transport.
	 *
	 * @param heartbeat heartbeat for this operation
	 * @param handler callback that receives the JSON array result or a reported failure
	 */
	public void sendHeartbeat(JsonObject heartbeat, Handler<AsyncResult<JsonArray>> handler) {
		handler.handle(Future.failedFuture(
				new UnsupportedOperationException("HttpDiscoveryClientV2.sendHeartbeat not implemented")));
	}

	/**
	 * Sends the message get available communication port request through the configured transport.
	 *
	 * @param portRange port range for this operation
	 * @param handler callback that receives the buffer result or a reported failure
	 */
	public void sendGetAvailableCommPortRequest(String portRange, Handler<AsyncResult<Buffer>> handler) {
		handler.handle(Future.failedFuture(new UnsupportedOperationException(
				"HttpDiscoveryClientV2.sendGetAvailableCommPortRequest not implemented")));
	}

	/**
	 * Handles the supplied join request for this HTTP discovery client v2.
	 *
	 * @param joinRequest join request for this operation
	 * @param handler callback that receives the JSON object result or a reported failure
	 */
	public void requestJoin(JsonArray joinRequest, Handler<AsyncResult<JsonObject>> handler) {
		final HttpClient httpClient;
		try {
			httpClient = createClient();
			HttpClientRequest req = httpClient.post(getDiscoveryURL().getPort(), getDiscoveryURL().getHost(),
					buildPath(HttpDiscoveryControllersV2.ROUTE_DISCOVERY_JOIN_REQUEST));
			req.headers().add(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);

			req.go(joinRequest).onComplete(ar -> {
				try {
					if (ar.succeeded()) {
						int code = ar.result().status().code();
						if (code == HttpResponseStatus.ACCEPTED.code() || code == HttpResponseStatus.OK.code()) {
							ar.result().bodyHandler(new DefaultHttpResponseBodyHandler() {
								@Override
								public void handle(Buffer event) {
									try {
										httpClient.close();
										JsonObject body = event != null ? event.toJsonObject() : new JsonObject();
										handler.handle(Future.succeededFuture(body));
									} catch (Exception e) {
										try {
											httpClient.close();
										} catch (Exception ignore) {
										}
										handler.handle(Future.failedFuture(e));
									}
								}
							});
						} else {
							httpClient.close();
							handler.handle(Future.failedFuture(new Exception(ar.result().toString())));
						}
					} else {
						try {
							httpClient.close();
						} catch (Exception ignore) {
						}
						handler.handle(Future.failedFuture(ar.cause()));
					}
				} catch (Exception e) {
					try {
						httpClient.close();
					} catch (Exception ignore) {
					}
					handler.handle(Future.failedFuture(e));
				}
			});
		} catch (Exception e) {
			handler.handle(Future.failedFuture(e));
		}
	}
}
