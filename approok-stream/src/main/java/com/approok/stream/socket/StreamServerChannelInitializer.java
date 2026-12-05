package com.approok.stream.socket;

import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerChannelInitializer;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import com.approok.stream.chain.ChainLink;

import io.netty.handler.codec.bytes.ByteArrayDecoder;
import io.netty.handler.codec.bytes.ByteArrayEncoder;
import io.netty.handler.ssl.SslHandler;

/**
 * Installs stream-specific inbound handling for accepted connections. It dispatches incoming
 * links to server chain state and forwards connection errors.
 */
public class StreamServerChannelInitializer
		extends AbstractServerChannelInitializer<ChainLinkSocket, AbstractInteractMessage> {

	/**
	 * Creates an initializer for the server's child channel pipeline.
	 *
	 * @param server hosting {@link StreamServer}
	 * @param serverConfig server transport and pipeline settings
	 */
	public StreamServerChannelInitializer(AbstractServer<ChainLinkSocket> server,
			AbstractTCPServerConfig serverConfig) {
		super(server, serverConfig);
	}

	@Override
	protected void initChannel(AbstractNetworkSocket<AbstractInteractMessage> ch) throws Exception {
		super.initChannel(ch);
		ch.onExceptionCaught(hnldrExc -> {
			if (getServer().onExceptionCaught() != null) {
				getServer().onExceptionCaught().handle(hnldrExc);
			}
		});

		ChainLinkSocket socket = (ChainLinkSocket) ch;
		StreamReceiver receiver = new StreamReceiver(getServer(), socket);
		socket.onChainTransferException(link -> {
			if (getServer().onChainTransferException() != null) getServer().onChainTransferException().handle(link);
		});
		socket.handler(message -> receiver.receive((ChainLink) message));
		socket.observeFinalReply(receiver::finalReply);
		socket.closeFuture().addListener(ignored -> receiver.close());

		if (getServerConfig().isSsl()) {

			if (ch.pipeline().get("ssl") != null) {
				SslHandler sslHandler = (SslHandler) ch.pipeline().get("ssl");
				sslHandler.handshakeFuture().addListener(hndlrSslHandshake -> {
					if (hndlrSslHandshake.isSuccess()) {
						if (getServer().getClientConnected() != null) {
							getServer().getClientConnected().handle((ChainLinkSocket) ch);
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

		}

		ch.pipeline().addLast("ByteArrayEncoder", new ByteArrayEncoder());
		ch.pipeline().addLast("ByteArrayDecoder", new ByteArrayDecoder());
		ch.pipeline().addLast("StreamServerHandlerAdapter", new StreamServerHandlerAdapter(getServer(), ch));

		if (!getServerConfig().isSsl() && getServer().getClientConnected() != null) {
			getServer().getClientConnected().handle((ChainLinkSocket) ch);
		}
	}

	/**
	 * Returns the stream-specific server owning this initializer.
	 *
	 * @return hosting server
	 */
	@Override
	public StreamServer getServer() {
		return (StreamServer) super.getServer();
	}

}
