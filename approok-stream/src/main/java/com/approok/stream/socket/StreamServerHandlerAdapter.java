package com.approok.stream.socket;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerHandlerAdapter;

import io.netty.channel.ChannelHandlerContext;

/** Adapts decoded inbound bytes on a server child channel to its stream socket. */
public class StreamServerHandlerAdapter
		extends AbstractServerHandlerAdapter<ChainLinkSocket, AbstractInteractMessage, byte[]> {

	/**
	 * Creates an adapter for an accepted stream connection.
	 *
	 * @param server owning stream server
	 * @param socket accepted {@link ChainLinkSocket}
	 */
	public StreamServerHandlerAdapter(AbstractServer<ChainLinkSocket> server,
			AbstractNetworkSocket<AbstractInteractMessage> socket) {
		super(server, socket);
	}
	
	

	/**
	 * Wraps a decoded frame and forwards it to the socket's inbound handler.
	 *
	 * @param ctx source channel context
	 * @param msg decoded message bytes
	 * @throws Exception if inbound processing fails
	 */
	@Override
	public void channelRead0(ChannelHandlerContext ctx, byte[] msg) throws Exception {
		try {
			getSocket().internalInboundHandler.handle(Buffer.buffer(msg), ctx.channel().hashCode());
			
		} catch (Exception e) {
			throw e;
		}
	}

	@Override
	public ChainLinkSocket getSocket() {
		return (ChainLinkSocket) super.getSocket();
	}
}
