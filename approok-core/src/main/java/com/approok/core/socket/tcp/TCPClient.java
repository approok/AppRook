package com.approok.core.socket.tcp;

import javax.net.ssl.SSLPeerUnverifiedException;

import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.type.SocketConnectionState;
import io.netty.channel.*;
import io.netty.handler.codec.bytes.ByteArrayDecoder;
import io.netty.handler.codec.bytes.ByteArrayEncoder;
import io.netty.handler.ssl.SslHandler;

/**
 * Connects to a TCP server and exposes a {@link TCPMessageSocket} for interaction
 * messages. Configure the client before connecting and use the connection future to
 * observe readiness. Close the client after use.
 * @see AbstractNetworkClient#close()
 * @author muharrem ugurelli
 */
public final class TCPClient extends AbstractNetworkClient<TCPMessageSocket, AbstractInteractMessage> {

	private final ClusterMessageDecoder clusterMessages;

	
	/**
	 * Creates a client with a configured destination for {@link #connect()}.
	 * @param context owning runtime context
	 * @param config connection settings
	 * @param host remote host
	 * @param port remote TCP port
	 */
	public TCPClient(Context context, NetworkClientConfig config,String host, int port) {
		super(context, config, host,  port);
		clusterMessages = config.clusterMessages();
	}
	
	/**
	 * Creates a client whose destination is supplied when connecting.
	 * @param context owning runtime context
	 * @param config connection settings
	 */
	public TCPClient(Context context, NetworkClientConfig config) {
		super(context, config);
		clusterMessages = config.clusterMessages();
	}

	/**
	 * Creates a client with an externally managed event loop group.
	 * @param context owning runtime context
	 * @param config connection settings
	 * @param eventLoopGroup group supplied and shut down by the caller
	 */
	public TCPClient(Context context, NetworkClientConfig config, EventLoopGroup eventLoopGroup) {
		super(context, config, eventLoopGroup);
		clusterMessages = config.clusterMessages();
	}

	/**
	 * Opens a connection with this client's configured transport policy. With mutual TLS
	 * enabled for cluster messaging, the future waits for server verification and a
	 * request for the client certificate.
	 *
	 * @return the ready socket or connection failure
	 */
	@Override
	public Future<TCPMessageSocket> connect() {
		if (clusterMessages == null || !clusterMessages.requiresAuthentication()) return super.connect();
		if (!getConfig().isSsl() || getConfig().isTrustAll() || !getConfig().isHostnameVerification()
				|| getConfig().getKeyStoreConfig() == null || getConfig().getTrustStoreConfig() == null) {
			return Future.failedFuture("Cluster peer authentication requires verified TLS with key and trust stores");
		}

		Future<TCPMessageSocket> connected = super.connect();

		var ready = Promise.<TCPMessageSocket>promise();
		connected.onSuccess(socket -> {
			SslHandler tls = socket.pipeline().get(SslHandler.class);
			if (tls == null) {
				socket.close();
				ready.tryFail(new SSLPeerUnverifiedException("Cluster connection has no TLS handler"));
				return;
			}
			tls.handshakeFuture().addListener(handshake -> {
				try {
					if (!handshake.isSuccess()) {
						ready.tryFail(handshake.cause());
						return;
					}
					var session = tls.engine().getSession();
					session.getPeerPrincipal();
					if (session.getLocalPrincipal() == null) {
						throw new SSLPeerUnverifiedException("Cluster peer did not request a client certificate");
					}
					ready.tryComplete(socket);
				} catch (Exception failure) {
					ready.tryFail(failure);
				} finally {
					if (ready.future().failed()) socket.close();
				}
			});
		}).onFailure(ready::tryFail);
		return ready.future();
	}

	@Override
	public ChannelHandler getChannelInitializer(Promise<TCPMessageSocket> connectHandler) {
		boolean discovery = getConfig().discoveryChannel();
		int configured = getConfig().getMaxInboundFrameBytes();
		int maxInboundFrameBytes = configured > 0 ? configured : discovery ? 256 * 1024
				: clusterMessages != null ? 8 * 1024 * 1024 : 0;
		return new ChannelInitializer<TCPMessageSocket>() {
			@Override
			public void initChannel(TCPMessageSocket ch) throws Exception {
				ch.setContext(getContext());
				ch.acceptClusterMessages(clusterMessages);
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
					if (ch.requiresClusterPeerAuthentication()) {
						var tls = p.get(SslHandler.class);
						if (!"HTTPS".equals(tls.engine().getSSLParameters().getEndpointIdentificationAlgorithm())) {
							throw new SSLPeerUnverifiedException("Cluster TLS endpoint verification is unavailable");
						}
						tls.setHandshakeTimeout(getConfig().getSslHandshakeTimeout(), getConfig().getSslHandshakeTimeoutUnit());
					}
				}

				p.addLast(new ByteArrayEncoder());
				ch.installInboundFrameDecoder(maxInboundFrameBytes, discovery);
				p.addLast(new ByteArrayDecoder(), TCPClientHandlerAdapter.create(connectHandler, ch));
			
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
