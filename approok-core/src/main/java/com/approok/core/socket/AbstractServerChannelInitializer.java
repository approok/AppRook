package com.approok.core.socket;

import com.approok.core.Context;
import com.approok.core.message.TCPMessage;
import com.approok.core.tls.SSLContextHelper;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import com.approok.core.type.TcpMessageCode;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.timeout.IdleStateHandler;

import javax.net.ssl.SSLEngine;

/**
 * Sets up accepted channels for the server's socket and message types.
 *
 * @param <T> the value type
 * @param <E> the element type
 */
public abstract class AbstractServerChannelInitializer<T, E> extends ChannelInitializer<AbstractNetworkSocket<E>> {

	private final Context mContext;
	private final AbstractTCPServerConfig serverConfig;
	private final SSLContextHelper mSslContextHelper;
	private final SslContext mSslContext;
	private final AbstractServer<T> server;
	private final boolean requirePeerAuthentication;

	/**
	 * Creates a server channel initializer with the supplied server and server configuration.
	 *
	 * @param server server for this operation
	 * @param serverConfig server configuration for this operation
	 */
	public AbstractServerChannelInitializer(AbstractServer<T> server, AbstractTCPServerConfig serverConfig) {
		this(server, serverConfig, false);
	}

	/**
	 * Creates an initializer that can require TLS client certificates for cluster channels.
	 *
	 * @param server owning server
	 * @param serverConfig network settings
	 * @param requirePeerAuthentication whether to require mutually authenticated TLS
	 */
	protected AbstractServerChannelInitializer(AbstractServer<T> server, AbstractTCPServerConfig serverConfig,
			boolean requirePeerAuthentication) {
		this.server = server;
		this.mContext = server.getContext();
		this.serverConfig = serverConfig;
		this.requirePeerAuthentication = requirePeerAuthentication;
		mSslContextHelper = SSLContextHelper.create(serverConfig);
		mSslContext = serverConfig.isSsl() ? mSslContextHelper.forServer(requirePeerAuthentication) : null;

	}

	@Override
	protected void initChannel(AbstractNetworkSocket<E> ch) throws Exception {

		ChannelPipeline p = ch.pipeline();
		AbstractNetworkSocket<E> socket = ch;
		socket.setContext(mContext);

		socket.onExceptionCaught(hnldrExc -> {
			if (getServer().onExceptionCaught() != null) {
				getServer().onExceptionCaught().handle(hnldrExc.getCause());
			}
		});

		if (serverConfig.isSsl()) {

 			SSLEngine engine = mSslContext.newEngine(ch.alloc(),ch.localAddress().getHostString(),ch.localAddress().getPort());
			engine.setUseClientMode(false);
			if (requirePeerAuthentication) {
				engine.setNeedClientAuth(true);
			} else {
				engine.setNeedClientAuth(serverConfig.getClientAuth() != ClientAuth.NONE);
				engine.setWantClientAuth(false);
			}
			engine.getSSLParameters().setEndpointIdentificationAlgorithm(null);

			if (serverConfig.getEnabledSecureTransportProtocols() != null && serverConfig.getEnabledSecureTransportProtocols().size() > 0) {
				engine.setEnabledProtocols(serverConfig.getEnabledSecureTransportProtocols().toArray(new String[0]));
			}

			if (serverConfig.getEnabledCipherSuites() != null && serverConfig.getEnabledCipherSuites().size() > 0) {
				engine.setEnabledCipherSuites(serverConfig.getEnabledCipherSuites().toArray(new String[0]));
			}

			SslHandler sslHandler = new SslHandler(engine);
			sslHandler.setHandshakeTimeout(serverConfig.getSslHandshakeTimeout(),
					serverConfig.getSslHandshakeTimeoutUnit());
			p.addLast("ssl", sslHandler);
		}

		socket.onHealthCheckHandler(hndlrHltCh -> {
			if (getServer().onHealthcheckRequest() != null) {
				getServer().onHealthcheckRequest().handle(ch);
			} else {
				ch.writeAndFlush(new TCPMessage().setCode(TcpMessageCode.TCP_SERVER_HEALT_CHECK_RESPONSE).serialize().toComBuff());
			}

		});

		if (serverConfig.getIdleTimeout() > 0) {
			p.addLast("idle",
					new IdleStateHandler(0, 0, serverConfig.getIdleTimeout(), serverConfig.getIdleTimeoutUnit()));
		}

	}

	/** {@return the server} */
	public AbstractServer<T> getServer() {
		return server;
	}

	/** {@return the server configuration} */
	public AbstractTCPServerConfig getServerConfig() {
		return serverConfig;
	}
}
