package com.approok.web.http.client;

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpRequestAttribute;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.InsecureRedirectException;
import com.approok.web.http.RedirectLocationMissingException;
import com.approok.web.http.RedirectLoopException;
import com.approok.web.http.discoveryV2.HttpClientResponseTimeoutException;

import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringEncoder;
import io.netty.handler.codec.http.multipart.HttpPostRequestEncoder;
import io.netty.handler.codec.http.multipart.HttpPostRequestEncoder.EncoderMode;
import io.netty.handler.codec.http.multipart.HttpPostRequestEncoder.ErrorDataEncoderException;
import io.netty.handler.codec.http.multipart.MemoryAttribute;
import io.netty.util.AsciiString;
import io.netty.util.CharsetUtil;
import io.netty.util.concurrent.ScheduledFuture;

/**
 * Mutable HTTP request configured before submission. Choose a body overload or set
 * request attributes before calling {@link #go()}. Observe the returned promise to
 * handle the response or failure.
 */
public class HttpClientRequest extends HttpRequest {

	private static final int MAX_REDIRECTS = 5;

	private List<HttpRequestAttribute> mBodyAttributes;

	private JsonObject basicAuthenticationPrincipals;

	private final HttpClient client;

	private ScheduledFuture<?> timeoutSc;

	/**
	 * Creates an outbound request with the client's default request headers.
	 *
	 * @param client HTTP client for this request
	 * @param httpVersion HTTP protocol version
	 * @param method request method
	 * @param uri request target
	 */
	public HttpClientRequest(HttpClient client, HttpVersion httpVersion, HttpMethod method, String uri) {
		super(httpVersion, method, uri, false);
		this.client = client;
		initHeaders();
	}

	private void initHeaders() {
		this.headers().add(HttpHeaderNames.HOST, getClient().getRemoteAddress().host());
		this.headers().add(HttpHeaderNames.USER_AGENT, HttpClient.DEFAULT_HEADER_USER_AGENT);
		this.headers().add(HttpHeaderNames.CONNECTION, HttpClient.DEFAULT_HEADER_CONNECTION);
		this.headers().add(HttpHeaderNames.ACCEPT, HttpClient.DEFAULT_HEADER_ACCEPT);
		this.headers().add(HttpHeaderNames.ACCEPT_ENCODING, HttpClient.DEFAULT_HEADER_ACCEPT_ENCODING);

	}

	/**
	 * Submits an HTTP request with the supplied body bytes.
	 *
	 * @param bufferBody request body buffer
	 * @return promise for the response or request failure
	 */
	public Promise<HttpServerResponse> go(Buffer bufferBody) {
		Promise<HttpServerResponse> promise = Promise.promise();
		executeWithRedirect(this, bufferBody, 0, promise);
		return promise;
	}

	/**
	 * Submits an HTTP request with a plain-text body.
	 *
	 * @param stringBody text to send
	 * @return promise for the response or request failure
	 */
	public Promise<HttpServerResponse> go(String stringBody) {
		this.headers().add(HttpHeaderNames.CONTENT_TYPE, HttpHeaderValues.TEXT_PLAIN);
		return go(Buffer.buffer(stringBody));
	}

	/**
	 * Serializes a JSON object as an HTTP request body.
	 *
	 * @param jsonBody JSON object to send
	 * @return promise for the response or request failure
	 */
	public Promise<HttpServerResponse> go(JsonObject jsonBody) {
		this.headers().add(HttpHeaderNames.CONTENT_TYPE, HttpHeaderValues.APPLICATION_JSON);
		return go(jsonBody.toBuffer());
	}

	/**
	 * Serializes a JSON array as an HTTP request body.
	 *
	 * @param jsonArrayBody JSON array to send
	 * @return promise for the response or request failure
	 */
	public Promise<HttpServerResponse> go(JsonArray jsonArrayBody) {
		this.headers().add(HttpHeaderNames.CONTENT_TYPE, HttpHeaderValues.APPLICATION_JSON);
		return go(jsonArrayBody.toBuffer());
	}

	/**
	 * Submits the current request using the client's connection and timeout settings.
	 * @return promise for the response or request failure
	 */
	public Promise<HttpServerResponse> go() {
		return go(getBody() == null ? Buffer.buffer() : getBody());
	}

	private void executeWithRedirect(HttpClientRequest req,
			Buffer bufferBody,
			int redirectCount,
			Promise<HttpServerResponse> promise) {

		if (req.getBasicAuthenticationPrincipals() != null) {
			String basicAuthEncode = HTTP_BASIC_AUTH_PREFIX
					+ Base64.getEncoder().encodeToString(
							(req.getBasicAuthenticationPrincipals().getString("userName") + ":" +
									req.getBasicAuthenticationPrincipals().getString("password")).getBytes());
			req.headers().set(HttpHeaderNames.AUTHORIZATION, basicAuthEncode);
		}

		req.getClient().connect().onSuccess(h -> {
			try {

				h.handler(hndlrResponse -> {

					if (isRedirectStatus(hndlrResponse.status())) {
						handleRedirect(hndlrResponse, req, bufferBody, redirectCount, promise, h);
						return;
					}

					if (req.timeoutSc != null) {
						req.timeoutSc.cancel(true);
					}
					promise.tryComplete(hndlrResponse);
				});

				if (req.params() != null) {
					QueryStringEncoder queryStringEncoder = new QueryStringEncoder(req.uri(), Charset.forName("UTF-8"));
					for (Entry<String, String> param : req.params().entrySet()) {
						queryStringEncoder.addParam(param.getKey(), param.getValue());
					}
					req.setUri(queryStringEncoder.toString());
				}

				if (req.method() == HttpMethod.GET) {
					req.setMethod(HttpMethod.GET);
					h.writeAndFlush(req);
					req.setTimeoutWorker(req.getClient().getConfig().getResponseTimeout(), h, promise);
				}

				h.onExceptionCaught(ex -> {
					promise.tryFail(ex);
				});

				if (req.method() == HttpMethod.POST) {

					req.setMethod(HttpMethod.POST);

					final String contentType = req.contentType();
					final boolean isUrlEncoded = HttpHeaderValues.APPLICATION_X_WWW_FORM_URLENCODED.toString()
							.equalsIgnoreCase(contentType);

					if ((req.mBodyAttributes == null && req.getFormData() == null) || isUrlEncoded) {

						FullHttpRequest request = new DefaultFullHttpRequest(req.protocolVersion(), req.method(), req.uri());
						request.headers().add(req.headers());

						if (isUrlEncoded && req.mBodyAttributes != null) {
							StringBuilder encodedBody = new StringBuilder();
							for (int i = 0; i < req.mBodyAttributes.size(); i++) {
								if (req.mBodyAttributes.get(i).getValue() != null) {
									encodedBody.append(URLEncoder.encode(req.mBodyAttributes.get(i).getName(), "UTF-8"));
									encodedBody.append("=");
									encodedBody.append(URLEncoder.encode(req.mBodyAttributes.get(i).getValue(), "UTF-8"));
									if (i < req.mBodyAttributes.size() - 1) {
										encodedBody.append("&");
									}
								}
							}
							request.headers().set(HttpHeaderNames.CONTENT_LENGTH, encodedBody.toString().length());
							request.content().clear().writeBytes(Buffer.buffer(encodedBody.toString()).getBytes());
						} else {
							request.headers().set(HttpHeaderNames.CONTENT_LENGTH, bufferBody.byteBuf().readableBytes());
							request.content().clear().writeBytes(bufferBody.byteBuf());
						}

						h.writeAndFlush(request);
						req.setTimeoutWorker(req.getClient().getConfig().getResponseTimeout(), h, promise);

					} else {
						try {
							io.netty.handler.codec.http.HttpRequest request = new DefaultHttpRequest(
									HttpVersion.HTTP_1_1, HttpMethod.POST, req.uri());

							for (Entry<String, String> entry : req.headers()) {
								request.headers().set(entry.getKey(), entry.getValue());
							}

							final boolean isMultipart = contentType != null
									&& contentType.toLowerCase().startsWith(HttpHeaderValues.MULTIPART_FORM_DATA.toString());

							HttpPostRequestEncoder encoder = new HttpPostRequestEncoder(
									mFactory, req, isMultipart, CharsetUtil.UTF_8, EncoderMode.RFC1738);

							initBodyAttributes(req, encoder, isMultipart);

							// IMPORTANT: finalizeRequest() updates headers (especially Content-Type with boundary)
							// and returns the request that must be sent.
							io.netty.handler.codec.http.HttpRequest finalRequest = encoder.finalizeRequest();

							h.write(finalRequest);

							req.setTimeoutWorker(req.getClient().getConfig().getResponseTimeout(), h, promise);
							if (encoder.isChunked()) {
								h.write(encoder);
							}
							h.flush();
							encoder.cleanFiles();
						} catch (Exception e) {
							promise.tryFail(e);
						}
					}
				}
			} catch (Exception e) {
				promise.tryFail(e);
			}

		}).onFailure(promise::tryFail);
	}

	private void handleRedirect(HttpServerResponse response,
			HttpClientRequest currentReq,
			Buffer originalBody,
			int redirectCount,
			Promise<HttpServerResponse> promise,
			HttpMessageSocket<HttpServerResponse> currentSocket) {

		if (redirectCount >= MAX_REDIRECTS) {
			promise.tryFail(new RedirectLoopException(MAX_REDIRECTS));
			cancelTimeout(currentReq);
			currentSocket.close();
			return;
		}

		String location = response.headers().get(HttpHeaderNames.LOCATION);
		if (location == null) {
			promise.tryFail(new RedirectLocationMissingException(response.status().code()));
			cancelTimeout(currentReq);
			currentSocket.close();
			return;
		}

		try {

			String hostHeader = currentReq.headers().get(HttpHeaderNames.HOST);
			String scheme = currentReq.getClient().getConfig().isSsl() ? "https" : "http";
			URI fromUri = new URI(scheme + "://" + hostHeader + currentReq.uri());

			URI targetUri = new URI(location);
			if (!targetUri.isAbsolute()) {
				targetUri = fromUri.resolve(targetUri);
			}

			if ("https".equalsIgnoreCase(fromUri.getScheme()) &&
					"http".equalsIgnoreCase(targetUri.getScheme())) {
				promise.tryFail(new InsecureRedirectException(fromUri, targetUri));
				cancelTimeout(currentReq);
				currentSocket.close();
				return;
			}

			cancelTimeout(currentReq);
			currentSocket.close();

			String newHost = targetUri.getHost();
			int newPort = targetUri.getPort();
			if (newPort == -1) {
				newPort = "https".equalsIgnoreCase(targetUri.getScheme()) ? 443 : 80;
			}

			String pathAndQuery = targetUri.getRawPath();
			if (targetUri.getRawQuery() != null && !targetUri.getRawQuery().isEmpty()) {
				pathAndQuery += "?" + targetUri.getRawQuery();
			}

			currentReq.getClient().setRemoteAddress(
					SocketAddress.inetSocketAddress(newPort, newHost));

			currentReq.setUri(pathAndQuery);
			currentReq.headers().set(HttpHeaderNames.HOST, newHost);

			if (hostHeader != null && !hostHeader.equalsIgnoreCase(newHost)) {
				currentReq.headers().remove(HttpHeaderNames.AUTHORIZATION);
			}

			Buffer nextBody = originalBody;
			if (HttpMethod.GET.equals(currentReq.method()) || HttpMethod.HEAD.equals(currentReq.method())) {
				nextBody = Buffer.buffer();
			}

			executeWithRedirect(currentReq, nextBody, redirectCount + 1, promise);

		} catch (URISyntaxException e) {
			promise.tryFail(e);
			cancelTimeout(currentReq);
			currentSocket.close();
		}
	}

	private void cancelTimeout(HttpClientRequest req) {
		if (req.timeoutSc != null) {
			req.timeoutSc.cancel(true);
			req.timeoutSc = null;
		}
	}

	private void initBodyAttributes(HttpClientRequest req, HttpPostRequestEncoder encoder, boolean isMultipart) throws ErrorDataEncoderException, IOException {

		if (req.mBodyAttributes != null) {
			for (HttpRequestAttribute httpRequestAttribute : req.mBodyAttributes) {

				if (isMultipart) {
					if (httpRequestAttribute.getValue() != null) {
						encoder.addBodyHttpData(new MemoryAttribute(
								httpRequestAttribute.getName(), httpRequestAttribute.getValue()));
					}
				} else {
					if (httpRequestAttribute.getValue() != null) {
						encoder.addBodyAttribute(httpRequestAttribute.getName(),
								httpRequestAttribute.getValue());
					}
				}

				if (httpRequestAttribute.getFile() != null) {
					encoder.addBodyFileUpload(
							httpRequestAttribute.getName(),
							httpRequestAttribute.getFile(),
							Files.probeContentType(httpRequestAttribute.getFile().toPath()),
							false);
				}
			}
		}

	}

	private boolean isRedirectStatus(HttpResponseStatus status) {
		int code = status.code();
		return code == 301 || code == 302 || code == 303 || code == 307 || code == 308;
	}

	private void setTimeoutWorker(int timeout, HttpMessageSocket<HttpServerResponse> h,
			Promise<HttpServerResponse> promise) {
		ScheduledFuture<?> sc = getClient().getEventLoopGroup().schedule(new Runnable() {
			@Override
			public void run() {
				h.close();
				promise.tryFail(new HttpClientResponseTimeoutException(timeout));
			}
		}, timeout, TimeUnit.MILLISECONDS);

		this.timeoutSc = sc;

	}

	/**
	 * Adds a named attribute to the outgoing form body.
	 *
	 * @param name form field name
	 * @param value form field value
	 */
	public void addBodyAttributes(String name, String value) {
		if (this.mBodyAttributes == null) {
			this.mBodyAttributes = new ArrayList<HttpRequestAttribute>();
		}
		HttpRequestAttribute attribute = new HttpRequestAttribute();
		attribute.setName(name);
		attribute.setValue(value);
		this.mBodyAttributes.add(attribute);
	}

	/**
	 * Adds a local file to the outgoing request's upload list.
	 *
	 * @param name multipart field name
	 * @param file file to upload
	 */
	public void addUploadFile(String name, File file) {
		if (this.mBodyAttributes == null) {
			this.mBodyAttributes = new ArrayList<HttpRequestAttribute>();
		}
		HttpRequestAttribute attribute = new HttpRequestAttribute();
		attribute.setName(name);
		attribute.setFile(file);
		this.mBodyAttributes.add(attribute);
	}

	/**
	 * Removes the attribute stored under the supplied form field name.
	 *
	 * @param name form field name to remove
	 */
	public void removeBodyAttributes(String name) {
		if (this.mBodyAttributes != null) {
			Optional<HttpRequestAttribute> attribute = mBodyAttributes.stream().filter(p -> p.getName().equals(name))
					.findFirst();
			if (attribute.isPresent()) {
				this.mBodyAttributes.remove(attribute.get());
			}

		}
	}

	/** {@return the client} */
	public HttpClient getClient() {
		return client;
	}

	/** {@return the basic authentication principals} */
	public JsonObject getBasicAuthenticationPrincipals() {
		return basicAuthenticationPrincipals;
	}

	/**
	 * Sets the basic authentication principals.
	 *
	 * @param basicAuthenticationPrincipals new basic authentication principals
	 */
	public void setBasicAuthenticationPrincipals(JsonObject basicAuthenticationPrincipals) {
		this.basicAuthenticationPrincipals = basicAuthenticationPrincipals;
	}

	/**
	 * Sets the values used to construct the Basic authorization header when the request is sent.
	 *
	 * @param userName account name
	 * @param password password used for Basic authentication
	 */
	public void setBasicAuthenticationPrincipals(String userName, String password) {
		this.basicAuthenticationPrincipals = new JsonObject();
		this.basicAuthenticationPrincipals.put("userName", userName);
		this.basicAuthenticationPrincipals.put("password", password);
	}

	/**
	 * Sets the content type.
	 *
	 * @param contentType new content type
	 */
	public void setContentType(AsciiString contentType) {
		headers().add(HttpHeaderNames.CONTENT_TYPE, contentType);
	}

}
