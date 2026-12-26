package com.approok.core.socket.tcp;

import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServerChannelInitializer;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.bytes.ByteArrayDecoder;
import io.netty.handler.codec.bytes.ByteArrayEncoder;
import io.netty.handler.ssl.SslHandler;

/** Configures accepted TCP channels for framed AppRook messaging. */
public class TCPServerChannelInitializer
		extends AbstractServerChannelInitializer<TCPMessageSocket, AbstractInteractMessage> {
	private final TCPListenerMetrics listener;
	private final int maxInboundFrameBytes;
	private final ClusterMessageDecoder clusterMessages;

	/**
	 * Creates a TCP server channel initializer with the supplied server and server configuration.
	 *
	 * @param server server for this operation
	 * @param serverConfig server configuration for this operation
	 */
	public TCPServerChannelInitializer(TCPServer server, TCPServerConfig serverConfig) {
		this(server, serverConfig, null);
	}

	TCPServerChannelInitializer(TCPServer server, TCPServerConfig serverConfig, TCPListenerMetrics listener) {
		super(server, serverConfig, server.requiresPeerAuthentication());
		this.listener = listener;
		int configured = serverConfig.getMaxInboundFrameBytes();
		this.maxInboundFrameBytes = configured > 0 ? configured : switch (server.kind()) {
			case CLUSTER_DISCOVERY -> 256 * 1024;
			case CLUSTER_COMMUNICATION -> 8 * 1024 * 1024;
			case APPLICATION -> 0;
		};
		this.clusterMessages = server.clusterMessages();
	}

	@Override
	protected void initChannel(AbstractNetworkSocket<AbstractInteractMessage> ch) throws Exception {
		TCPConnectionMeter meter = listener == null ? null : new TCPConnectionMeter(listener);
		if (meter != null) {
			ch.pipeline().addFirst("tcpMetrics", meter);
			((TCPMessageSocket) ch).observeMessageErrors(listener.messageErrors::increment);
		}
		super.initChannel(ch);
		((TCPMessageSocket) ch).acceptClusterMessages(clusterMessages);

		ch.onExceptionCaught(hnldrExc -> {
			if (getServer().onExceptionCaught() != null) {
				getServer().onExceptionCaught().handle(hnldrExc.getCause());
			} 
		});

		if (getServerConfig().isSsl()) {

			if (ch.pipeline().get("ssl") != null) {
				SslHandler sslHandler = (SslHandler) ch.pipeline().get("ssl");
				sslHandler.handshakeFuture().addListener(hndlrSslHandshake -> {
					if (!hndlrSslHandshake.isSuccess()) {
						if (meter != null) meter.handshakeFailed(hndlrSslHandshake.cause());
						if (getServer().getClientConnectionFailure() != null) {
							getServer().getClientConnectionFailure().handle(hndlrSslHandshake.cause());
						}
						if (ch.exceptionCaught() != null) {
							ch.exceptionCaught().handle(hndlrSslHandshake.cause());
						}
					}
				});
			}
		}

		ch.pipeline().addLast("ByteArrayEncoder", new ByteArrayEncoder());
		((TCPMessageSocket) ch).installInboundFrameDecoder(maxInboundFrameBytes,
				getServer().kind() == TCPServer.Kind.CLUSTER_DISCOVERY);
		ch.pipeline().addLast("ByteArrayDecoder", new ByteArrayDecoder());
		ch.pipeline().addLast("TCPServerHandlerAdapter", new TCPServerHandlerAdapter(getServer(), ch, meter));

		if (!getServerConfig().isSsl() && getServer().getClientConnected() != null) {
			getServer().getClientConnected().handle((TCPMessageSocket) ch);
		}
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext context, Throwable cause) throws Exception {
		if (listener != null) listener.channelErrors.increment();
		super.exceptionCaught(context, cause);
	}

	@Override
	public TCPServer getServer() {
		return (TCPServer) super.getServer();
	}

}
