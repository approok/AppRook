package com.approok.web.http.client;

import java.net.InetSocketAddress;

import com.approok.core.Context;
import com.approok.core.async.Promise;
import com.approok.core.socket.SocketAddress;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServerResponse;

import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpContentDecompressor;
import io.netty.handler.proxy.HttpProxyHandler;
import io.netty.handler.proxy.ProxyHandler;
import io.netty.handler.proxy.Socks4ProxyHandler;
import io.netty.handler.proxy.Socks5ProxyHandler;
import io.netty.handler.stream.ChunkedWriteHandler;

/**
 * Builds the outbound HTTP pipeline for a client socket, including a response decoder and optional TLS based on the client configuration.
 */
public class HttpClientInitializer extends ChannelInitializer<HttpMessageSocket<HttpServerResponse>> {

	private final HttpClientConfig config;

	private HttpMessageSocket<HttpServerResponse> channel;
	private ChannelPipeline channelPipeline;

	private final HttpClient client;

	private Promise<HttpMessageSocket<HttpServerResponse>> connectHandler;

	/**
	 * Creates a HTTP client initializer with the supplied HTTP client, configuration and connect handler.
	 *
	 * @param httpClient HTTP client for this operation
	 * @param config settings to use
	 * @param connectHandler connect handler for this operation
	 */
	public HttpClientInitializer(HttpClient httpClient, HttpClientConfig config,
			Promise<HttpMessageSocket<HttpServerResponse>> connectHandler) {
		this.client = httpClient;
		this.config = config;
		this.connectHandler = connectHandler;
	}

	@Override
	protected void initChannel(HttpMessageSocket<HttpServerResponse> ch) throws Exception {

		ch.setContext(getContext());
		ChannelPipeline p = ch.pipeline();

		if (getConfig().getProxyConfig() != null) {
			ProxyHandler proxy;
			InetSocketAddress proxyAddress = SocketAddress
					.inetSocketAddress(getConfig().getProxyConfig().getPort(), getConfig().getProxyConfig().getHost())
					.asInetSocketAddress();

			switch (getConfig().getProxyConfig().getType()) {
			default:
			case HTTP:
				proxy = getConfig().getProxyConfig().getUsername() != null
						&& getConfig().getProxyConfig().getPassword() != null
								? new HttpProxyHandler(proxyAddress, getConfig().getProxyConfig().getUsername(),
										getConfig().getProxyConfig().getPassword())
								: new HttpProxyHandler(proxyAddress);
				break;
			case SOCKS5:
				proxy = getConfig().getProxyConfig().getUsername() != null
						&& getConfig().getProxyConfig().getPassword() != null
								? new Socks5ProxyHandler(proxyAddress, getConfig().getProxyConfig().getUsername(),
										getConfig().getProxyConfig().getPassword())
								: new Socks5ProxyHandler(proxyAddress);
				break;
			case SOCKS4:
				proxy = getConfig().getProxyConfig().getUsername() != null
						? new Socks4ProxyHandler(proxyAddress, getConfig().getProxyConfig().getUsername())
						: new Socks4ProxyHandler(proxyAddress);
				break;
			}
			p.addFirst("proxy", proxy);
		}
		
		if (getConfig().isSsl()) {
			getClient().initSslHandler(ch, p);
		}

		p.addLast("httpClientCodec", new HttpClientCodec(getConfig().getMaxInitialLineLength(),
				getConfig().getMaxHeaderSize(), getConfig().getMaxChunkSize()));

	
		p.addLast("inflater", new HttpContentDecompressor());
		p.addLast("chunkedWriter", new ChunkedWriteHandler());
		

		p.addLast(new HttpClientHandlerAdapter(connectHandler, ch));

		setChannel(ch);
		setChannelPipeline(p);

	}

	/** {@return the hosting AppRook context} */
	public Context getContext() {
		return client.getContext();
	}

	/** {@return the configuration} */
	public HttpClientConfig getConfig() {
		return config;
	}

	/** {@return the channel} */
	public HttpMessageSocket<HttpServerResponse> getChannel() {
		return channel;
	}

	/**
	 * Sets the channel.
	 *
	 * @param channel new channel
	 */
	public void setChannel(HttpMessageSocket<HttpServerResponse> channel) {
		this.channel = channel;
	}

	/** {@return the channel pipeline} */
	public ChannelPipeline getChannelPipeline() {
		return channelPipeline;
	}

	/**
	 * Sets the channel pipeline.
	 *
	 * @param channelPipeline new channel pipeline
	 */
	public void setChannelPipeline(ChannelPipeline channelPipeline) {
		this.channelPipeline = channelPipeline;
	}

	/** {@return the client} */
	public HttpClient getClient() {
		return client;
	}

}
