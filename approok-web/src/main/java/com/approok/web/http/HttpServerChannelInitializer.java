package com.approok.web.http;

import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerChannelInitializer;
import com.approok.core.socket.http.HttpServerDiagnostics.Listener;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.socket.HttpWebSocketHandlerAdapter;
import com.approok.web.socket.WebSocketFrameHandler;

import io.netty.handler.codec.compression.StandardCompressionOptions;
import io.netty.handler.codec.http.HttpContentCompressor;
import io.netty.handler.codec.http.HttpServerExpectContinueHandler;
import io.netty.handler.codec.http.cors.CorsConfig;
import io.netty.handler.codec.http.cors.CorsHandler;
import io.netty.handler.codec.http.websocketx.WebSocketServerProtocolHandler;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.stream.ChunkedWriteHandler;

/** Installs HTTP decoding and the configured protocol handlers on a server child socket. */
public class HttpServerChannelInitializer extends AbstractServerChannelInitializer<HttpMessageSocket<HttpRequest>, HttpRequest> {
	private final Listener observation;
	private final CorsConfig cors;

	/**
	 * Creates a HTTP server channel initializer with the supplied server and server configuration.
	 *
	 * @param server server for this operation
	 * @param serverConfig server configuration for this operation
	 */
	public HttpServerChannelInitializer(AbstractServer<HttpMessageSocket<HttpRequest>> server, HttpServerConfig serverConfig) {
		this(server, serverConfig, null, serverConfig.getCorsConfig().toNettyCorsConfig());
	}

	HttpServerChannelInitializer(AbstractServer<HttpMessageSocket<HttpRequest>> server, HttpServerConfig serverConfig,
			Listener observation, CorsConfig cors) {
		super(server, serverConfig, serverConfig instanceof HttpDiscoveryServerConfig && serverConfig.isSsl()
				&& serverConfig.getClientAuth() == io.netty.handler.ssl.ClientAuth.REQUIRE
				&& serverConfig.getTrustStoreConfig() != null);
		this.observation = observation;
		this.cors = cors;
	}

	@Override
	protected void initChannel(AbstractNetworkSocket<HttpRequest> ch) throws Exception {
		super.initChannel(ch);
		HttpMessageSocket<HttpRequest> socket = (HttpMessageSocket<HttpRequest>) ch;

		socket.handler(hndlrReq -> {
			getServer().getRequestHandler().handle(hndlrReq);
		});

		if (ch.pipeline().get("ssl") != null) {
			SslHandler sslHandler = (SslHandler) ch.pipeline().get("ssl");
			sslHandler.handshakeFuture().addListener(hndlrSslHandshake -> {
				if (hndlrSslHandshake.isSuccess()) {
					if (getServer().getClientConnected() != null) {
						getServer().getClientConnected().handle((HttpMessageSocket<HttpRequest>) ch);
					}
				} else {
					if (getServer().getClientConnectionFailure() != null) {
						getServer().getClientConnectionFailure().handle(hndlrSslHandshake.cause());
					}
					if (ch.exceptionCaught() != null) {
						ch.exceptionCaught().handle(hndlrSslHandshake.cause());
					}
				}
			});
		}

		if (getServer().getConfig().isCompressionSupported()) {
			ch.pipeline().addLast("supportCompression", new HttpContentCompressor(StandardCompressionOptions.gzip()));
		}

		WiLabsHttpRequestDecoder decoder = new WiLabsHttpRequestDecoder(getServer().getConfig());
		ch.pipeline().addLast("requestDecoder", decoder);
		ch.pipeline().addLast("responseEncoder", new WiLabsHttpResponseEncoder(decoder));
		if (observation != null) ch.pipeline().addLast("httpRequestMeter", new HttpRequestMeter(observation,
				getServer().getContext(), com.approok.core.telemetry.RuntimeTracer.Kind.HTTP_SERVER));

		if (getServer().rejectsPipelinedRequests()) {
			ch.pipeline().addLast("rejectPipelinedRequests", new HttpRequestOverlapGuard());
		}

		ch.pipeline().addLast(new ChunkedWriteHandler());

		if (getServer().getConfig().isHandle100ContinueAutomatically()) {
			ch.pipeline().addLast("respondExpectContinue", new HttpServerExpectContinueHandler());
		}

		if (cors.isCorsSupportEnabled()) {
			ch.pipeline().addLast(new CorsHandler(cors));
		}
		if (getServer().getConfig().getHttpSecurityConfig() != null) {
			ch.pipeline().addLast("httpSecurity", new HttpSecurityHandler(getServer().getConfig().getHttpSecurityConfig()));
		}

		ch.pipeline().addLast("requestHandler", new HttpServerHandlerAdapter(getServer(), ch));

		if (!getServerConfig().isSsl() && getServer().getClientConnected() != null) {
			getServer().getClientConnected().handle(socket);
		}
		

		if (getServerConfig().isWebSocketEnabled()) {
			ch.pipeline().addLast("webSocketHandlerAdapter", new HttpWebSocketHandlerAdapter(getServer(), ch));
			WebSocketServerProtocolHandler wsHandler = new WebSocketServerProtocolHandler(getServerConfig().getWebSocketConfig().getWebSocketPath(), null, true);
			ch.pipeline().addLast("webSocket", wsHandler);
			ch.pipeline().addLast("webSocketFrameHandler", new WebSocketFrameHandler(getServer()));
		}

		socket.onExceptionCaught(ex -> {
			if (getServer().onExceptionCaught() != null) {
				getServer().onExceptionCaught().handle(ex);
			}
			ch.close();
			socket.close();
		});

	}

	@Override
	public HttpServer getServer() {
		return (HttpServer) super.getServer();
	}

	@Override
	public HttpServerConfig getServerConfig() {
		return (HttpServerConfig) super.getServerConfig();
	}

}
