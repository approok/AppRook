package com.approok.web.http.client;

import com.approok.core.Context;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.AbstractNetworkClient;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.HttpHeaderValues;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServerResponse;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.EventLoopGroup;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.util.AsciiString;

/**
 * Creates request builders backed by a Netty HTTP connection. Configure timeouts, TLS,
 * and endpoint settings before submitting requests. Close the client when finished.
 */
public class HttpClient extends AbstractNetworkClient<HttpMessageSocket<HttpServerResponse>, HttpServerResponse>
		implements WebClient {

	/** Default header user agent. */
	public static final AsciiString DEFAULT_HEADER_USER_AGENT = HttpHeaderValues.APPROOK_HTTP_CLIENT;
	/** Default header connection. */
	public static final AsciiString DEFAULT_HEADER_CONNECTION = HttpHeaderValues.KEEP_ALIVE;
	/** Default header accept. */
	public static final AsciiString DEFAULT_HEADER_ACCEPT = HttpHeaderValues.ACECEPT_ALL;
	/** Default header accept encoding. */
	public static final AsciiString DEFAULT_HEADER_ACCEPT_ENCODING = new AsciiString(
			HttpHeaderValues.GZIP + "," + HttpHeaderValues.DEFLATE );

	/**
	 * Creates an HTTP client using the context and its client transport settings.
	 *
	 * @param context hosting AppRook context
	 * @param config settings to use
	 */
	public HttpClient(Context context, HttpClientConfig config) {
		super(context, config);
	}

	/**
	 * Creates an HTTP client using a supplied event loop group.
	 *
	 * @param context hosting AppRook context
	 * @param config settings to use
	 * @param eventLoopGroup group used for outbound connection and I/O callbacks
	 */
	public HttpClient(Context context, HttpClientConfig config, EventLoopGroup eventLoopGroup) {
		super(context, config, eventLoopGroup);

	}

	@Override
	public ChannelHandler getChannelInitializer(Promise<HttpMessageSocket<HttpServerResponse>> connectHandler) {
		HttpClientInitializer clientInitializer = new HttpClientInitializer(this, getConfig(), connectHandler);
		return clientInitializer;
	}

	/**
	 * Builds a request for the selected HTTP method.
	 * @param method request method
	 * @param port destination TCP port
	 * @param host destination host
	 * @param uri request path and optional query string
	 * @return request to configure and submit
	 */
	@Override
	public HttpClientRequest request(HttpMethod method, int port, String host, String uri) {
		this.setRemoteAddress(SocketAddress.inetSocketAddress(port, host));
		return new HttpClientRequest(this, HttpVersion.HTTP_1_1, method, uri);
	}

	/**
	 * Builds a GET request without submitting it.
	 * @param port destination TCP port
	 * @param host destination host
	 * @param uri request path and optional query string
	 * @return request to submit via its completion API
	 */
	@Override
	public HttpClientRequest get(int port, String host, String uri) {
		return request(HttpMethod.GET, port, host, uri);
	}

	@Override
	public HttpClientRequest post(int port, String host, String uri, Buffer requestBody, AsciiString contentType) {
		HttpClientRequest request = request(HttpMethod.POST, port, host, uri);
		request.setBody(requestBody);
		if (contentType != null) {
			request.headers().add(HttpHeaderNames.CONTENT_TYPE, contentType);
		}
		return request;
	}

	@Override
	public HttpClientRequest post(int port, String host, String uri) {
		return post(port, host, uri, null, null);
	}

	@Override
	public HttpClientRequest post(int port, String host, String uri, Buffer requestBody) {
		return post(port, host, uri, requestBody, HttpHeaderValues.APPLICATION_OCTET_STREAM);
	}

	@Override
	public HttpClientRequest post(int port, String host, String uri, String requestBody) {
		return post(port, host, uri, Buffer.buffer(requestBody), HttpHeaderValues.TEXT_PLAIN);
	}

	@Override
	public HttpClientRequest post(int port, String host, String uri, JsonObject requestBody) {
		return post(port, host, uri, requestBody.toBuffer(), HttpHeaderValues.APPLICATION_JSON);
	}

	@Override
	public Class<? extends Channel> getSocketClass() {
		return HttpMessageSocket.class;
	}

	@Override
	public void startReconnectCycle(int remainingConnectAttempts) {
	}

	@Override
	public HttpClientConfig getConfig() {
		return (HttpClientConfig) super.getConfig();
	}



}
