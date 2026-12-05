package com.approok.core.socket.tcp;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerHandlerAdapter;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.ssl.SslHandler;
import io.netty.handler.ssl.SslHandshakeCompletionEvent;

import javax.net.ssl.SSLPeerUnverifiedException;

/** Handles byte frames and connection events for an accepted TCP channel. */
public class TCPServerHandlerAdapter extends AbstractServerHandlerAdapter<TCPMessageSocket, AbstractInteractMessage,byte[]> {
	private final TCPConnectionMeter meter;
	private boolean authenticated;

	/**
	 * Creates a TCP server handler adapter with the supplied server and socket.
	 *
	 * @param server server for this operation
	 * @param socket socket for this operation
	 */
	public TCPServerHandlerAdapter(AbstractServer<TCPMessageSocket> server,
			AbstractNetworkSocket<AbstractInteractMessage> socket) {
		this(server, socket, null);
	}

	TCPServerHandlerAdapter(AbstractServer<TCPMessageSocket> server,
			AbstractNetworkSocket<AbstractInteractMessage> socket, TCPConnectionMeter meter) {
		super(server, socket);
		this.meter = meter;
	}

	@Override
	public void channelActive(ChannelHandlerContext ctx) throws Exception {
		if (!getSocket().requiresClusterPeerAuthentication()) super.channelActive(ctx);
	}

	@Override
	public void channelInactive(ChannelHandlerContext ctx) throws Exception {
		if (!getSocket().requiresClusterPeerAuthentication() || authenticated) super.channelInactive(ctx);
	}

	@Override
	public void userEventTriggered(ChannelHandlerContext ctx, Object event) throws Exception {
		if (getSocket().requiresClusterPeerAuthentication() && event instanceof SslHandshakeCompletionEvent handshake
				&& handshake.isSuccess() && !authenticated) {
			try {
				ctx.pipeline().get(SslHandler.class).engine().getSession().getPeerPrincipal();
			} catch (SSLPeerUnverifiedException failure) {
				ctx.close();
				throw failure;
			}
			authenticated = true;
			super.channelActive(ctx);
		}
		super.userEventTriggered(ctx, event);
	}

	@Override
	public void channelRead0(ChannelHandlerContext ctx, byte[] msg) {
		if (getSocket().requiresClusterPeerAuthentication() && !authenticated) {
			ctx.close();
			return;
		}
		Buffer chunk = Buffer.buffer(msg);
		try {
			getSocket().internalInboundHandler.handle(chunk, ctx.channel().hashCode());
		} finally {
			chunk.release();
		}
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext context, Throwable cause) throws Exception {
		if (meter != null) meter.channelFailed(cause);
		super.exceptionCaught(context, cause);
	}
	
	
	@Override
	public TCPMessageSocket getSocket() {
		return (TCPMessageSocket) super.getSocket();
	}




}
