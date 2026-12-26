package com.approok.stream.socket;

import com.approok.core.Context;
import com.approok.core.async.Promise;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.AbstractNetworkClient;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.stream.provider.SocketOutputTarget;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.codec.bytes.ByteArrayEncoder;

/**
 * TCP client for stream links and transfer replies. Wait for the connection future
 * before using the socket and close the client after transfer.
 */
public final class StreamClient extends AbstractNetworkClient<ChainLinkSocket, AbstractInteractMessage> {

	private volatile int maxFrameBytes = StreamFrameDecoder.DEFAULT_MAX_FRAME_BYTES;

	/**
	 * Creates a stream client with the supplied hosting AppRook context and configuration.
	 *
	 * @param context hosting AppRook context
	 * @param config settings to use
	 */
	public StreamClient(Context context, NetworkClientConfig config) {
		super(context, config);
	}

	/** {@return the inbound frame limit for the next connection, in bytes} */
	public int getMaxFrameBytes() {
		int tcpLimit = getConfig().getMaxInboundFrameBytes();
		return tcpLimit > 0 ? Math.min(maxFrameBytes, tcpLimit) : maxFrameBytes;
	}

	/**
	 * Sets the inbound serialized frame limit, excluding the TCP delimiter.
	 * Set this before connecting. Each connection captures the limit for its pipeline.
	 * The default is 4 MiB.
	 *
	 * @param maxFrameBytes positive maximum serialized frame size
	 * @return this client
	 */
	public StreamClient setMaxFrameBytes(int maxFrameBytes) {
		this.maxFrameBytes = StreamFrameDecoder.requirePositive(maxFrameBytes);
		return this;
	}

	@Override
	public ChannelHandler getChannelInitializer(Promise<ChainLinkSocket> connectHandler) {
		int frameLimit = getMaxFrameBytes();
		return new ChannelInitializer<ChainLinkSocket>() {
			@Override
			public void initChannel(ChainLinkSocket ch) throws Exception {
				ch.setContext(getContext());
				ChannelPipeline p = ch.pipeline();

				ch.onConnectionClosed(hndlrClose -> {
					if (ch.mSocketOutputTarget instanceof SocketOutputTarget target && target.isChainManaged()) {
						close();
					} else if (getConfig().getReconnectAttempts() > 0) {
						startReconnectCycle(getConfig().getReconnectAttempts());
					} else {
						close();
					}
				});

				if (getConfig().isSsl()) {
					initSslHandler(ch, p);
				}

				p.addLast(new ByteArrayEncoder());
				ch.installInboundFrames(frameLimit);
				p.addLast(StreamClientHandlerAdapter.create(connectHandler, ch));
			}
		};
	}

	@Override
	public Class<? extends Channel> getSocketClass() {
		return ChainLinkSocket.class;
	}

	@Override
	public void startReconnectCycle(int remainingConnectAttempts) {
		if (remainingConnectAttempts > 0) {
			getContext().logger().warn("TCP Client reconnect cycle started. Remaining Connect Attempts -> "
					+ remainingConnectAttempts + "/" + getConfig().getReconnectAttempts());

			getContext().timer(reConnect -> {
				doConnect(remainingConnectAttempts - 1);

			}, getConfig().getReconnectInterval());

		}
	}

	@Override
	public StreamClient setRemoteAddress(SocketAddress remoteAddress) {
		return (StreamClient) super.setRemoteAddress(remoteAddress);
	}

}
