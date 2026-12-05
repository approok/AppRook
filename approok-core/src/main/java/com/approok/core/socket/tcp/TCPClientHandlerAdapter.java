package com.approok.core.socket.tcp;

import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.ssl.SslHandler;

/** Adapts Netty TCP client events to the AppRook message socket. */
public class TCPClientHandlerAdapter extends AbstractClientHandlerAdapter<TCPMessageSocket> {

	/** Socket. */
	protected TCPMessageSocket mSocket;
	/** Connect handler. */
	protected Promise<TCPMessageSocket> mConnectHandler;

	/** Creates a TCP client handler adapter for use by the hosting component. */
	public TCPClientHandlerAdapter() {

	}

	/**
	 * Creates a TCP client handler adapter from the supplied input.
	 *
	 * @param connectHandler connect handler for this operation
	 * @param socket socket for this operation
	 * @return the resulting TCP client handler adapter
	 */
	public static TCPClientHandlerAdapter create(Promise<TCPMessageSocket> connectHandler, TCPMessageSocket socket) {
		TCPClientHandlerAdapter adapter = new TCPClientHandlerAdapter();
		adapter.mSocket = socket;
		adapter.mConnectHandler = connectHandler;
		return adapter;
	}

	@Override
	public void channelRead(ChannelHandlerContext ctx, Object msg) {
		if (getSocket().requiresClusterPeerAuthentication()) {
			var tls = ctx.pipeline().get(SslHandler.class);
			if (!tls.handshakeFuture().isSuccess() || tls.engine().getSession().getLocalPrincipal() == null) {
				ctx.close();
				return;
			}
		}
		Buffer chunk = Buffer.buffer((byte[]) msg);
		try {
			getSocket().internalInboundHandler.handle(chunk, ctx.hashCode());
		} finally {
			chunk.release();
		}
	}

	@Override
	public TCPMessageSocket getSocket() {
		return mSocket;
	}

	@Override
	public Promise<TCPMessageSocket> getConnectHandler() {
		return mConnectHandler;
	}

}
