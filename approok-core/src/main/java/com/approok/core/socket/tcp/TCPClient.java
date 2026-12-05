package com.approok.core.socket.tcp;

import com.approok.core.Context;
import com.approok.core.async.Promise;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.type.SocketConnectionState;
import io.netty.channel.*;
import io.netty.handler.codec.bytes.ByteArrayDecoder;
import io.netty.handler.codec.bytes.ByteArrayEncoder;

/**
 * Connects to a TCP server and exposes a {@link TCPMessageSocket} for interaction
 * messages. Configure the client before connecting and use the connection future to
 * observe readiness. Close the client after use.
 * @see AbstractNetworkClient#close()
 * @author muharrem ugurelli
 */
public final class TCPClient extends AbstractNetworkClient<TCPMessageSocket, AbstractInteractMessage> {

	
	/**
	 * Creates a client with a configured destination for {@link #connect()}.
	 * @param context owning runtime context
	 * @param config connection settings
	 * @param host remote host
	 * @param port remote TCP port
	 */
	public TCPClient(Context context, NetworkClientConfig config,String host, int port) {
		super(context, config, host,  port);
	}
	
	/**
	 * Creates a client whose destination is supplied when connecting.
	 * @param context owning runtime context
	 * @param config connection settings
	 */
	public TCPClient(Context context, NetworkClientConfig config) {
		super(context, config);
	}

	/**
	 * Creates a client with an externally managed event loop group.
	 * @param context owning runtime context
	 * @param config connection settings
	 * @param eventLoopGroup group supplied and shut down by the caller
	 */
	public TCPClient(Context context, NetworkClientConfig config, EventLoopGroup eventLoopGroup) {
		super(context, config, eventLoopGroup);
	}

	@Override
	public ChannelHandler getChannelInitializer(Promise<TCPMessageSocket> connectHandler) {
		return new ChannelInitializer<TCPMessageSocket>() {
			@Override
			public void initChannel(TCPMessageSocket ch) throws Exception {
				ch.setContext(getContext());
				ChannelPipeline p = ch.pipeline();

				ch.onConnectionClosed(hndlrClose -> {
					if (getConfig().getReconnectAttempts() > 0) {
						startReconnectCycle(getConfig().getReconnectAttempts());
					}else {
						close();
					}
				});

				if (getConfig().isSsl()) {
					initSslHandler(ch, p);
				}

				p.addLast(new ByteArrayEncoder(), new ByteArrayDecoder(),
						TCPClientHandlerAdapter.create(connectHandler, (TCPMessageSocket) ch));
			
			}
		};
	}

	@Override
	public Class<? extends Channel> getSocketClass() {
		return TCPMessageSocket.class;
	}

	@Override
	public void startReconnectCycle(int remainingConnectAttempts) {
		if (remainingConnectAttempts > 0) {
			setConnectionState(SocketConnectionState.RECONNECTING);
			getContext().logger().warn("TCP Client reconnect cycle started. Remaining Connect Attempts -> "
					+ remainingConnectAttempts + "/" + getConfig().getReconnectAttempts());
			EventLoopGroup group = getEventLoopGroup();
			if (group == null || group.isShuttingDown()) return;
			group.schedule(() -> {
				if (mBootstrap != null && !group.isShuttingDown()) doConnect(remainingConnectAttempts - 1);
			}, getConfig().getReconnectInterval(), java.util.concurrent.TimeUnit.MILLISECONDS);
		} else {
			close();
			if (onConnectionClosed() != null) {
				onConnectionClosed().handle(null);
			}
		}
	}

	@Override
	public TCPClient setRemoteAddress(SocketAddress remoteAddress) {
		return (TCPClient) super.setRemoteAddress(remoteAddress);
	}
	


}