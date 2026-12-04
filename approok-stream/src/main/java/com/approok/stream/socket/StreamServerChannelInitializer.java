package com.approok.stream.socket;

import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerChannelInitializer;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import com.approok.stream.chain.BufferChain;
import com.approok.stream.chain.Chain;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.chain.FileChain;
import com.approok.stream.chain.NewChainTransferRequest;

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

		((ChainLinkSocket) ch).onChainTransferException(f -> {
			if (((ChainLinkSocket) ch).onChainTransferException() != null) {
				getServer().onChainTransferException().handle(f);
			}

		});

		ch.handler(hndlrChainLink -> {
			ChainLink chainLink = (ChainLink) hndlrChainLink;
			if (!getServer().getChains().containsKey(chainLink.getChainId())) {
				Chain chain = null;
				switch (chainLink.getChainType()) {
				case BUFFER:
					chain = BufferChain.fromJson(chainLink.getChainInfo());
					break;
				case FILE:
					chain = FileChain.fromJson(chainLink.getChainInfo());
					break;
				case SOCKET:
					// chain = FileChain.fromJson(hndlrReceive.getChainInfo());
					break;
				default:
					break;
				}
				chain.setContext(getServer().getContext());
				getServer().getChains().put(chainLink.getChainId(), chain);

				if (getServer().onNewChainTransferRequest() != null) {
					getServer().onNewChainTransferRequest()
							.handle(NewChainTransferRequest.create(chain, chainLink, hndlrNewReq -> {
								if (hndlrNewReq.succeeded()) {
									if (getServer().chainLinkReceivedListeners() != null) {
										try {
											getServer().invokeChainLinkReceived((ChainLink) hndlrChainLink, getServer()
													.getChains().get(chainLink.getChainId()).getOutputProvider());
										} catch (Exception e) {
											e.printStackTrace();
											chainLink.sendTransferException(e);
										}

									}
								} else {
									hndlrNewReq.cause().printStackTrace();
									chainLink.sendTransferException(hndlrNewReq.cause());
								}
							}));
				}
			} else {
				getServer().invokeChainLinkReceived(chainLink,
						getServer().getChains().get(chainLink.getChainId()).getOutputProvider());
				if (chainLink.isChainComplated()) {
					if (getServer().getChains().get(chainLink.getChainId()).onChainTransferComplated() != null) {
						getServer().getChains().get(chainLink.getChainId()).onChainTransferComplated()
								.handle(chainLink);
					}
					getServer().getChains().remove(chainLink.getChainId());

				}
			}

		});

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
