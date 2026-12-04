package com.approok.core.socket.tcp;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerHandlerAdapter;
import io.netty.channel.ChannelHandlerContext;

/** Handles byte frames and connection events for an accepted TCP channel. */
public class TCPServerHandlerAdapter extends AbstractServerHandlerAdapter<TCPMessageSocket, AbstractInteractMessage,byte[]> {
	private final TCPConnectionMeter meter;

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
	public void channelRead0(ChannelHandlerContext ctx, byte[] msg) throws Exception {
		try {
			getSocket().internalInboundHandler.handle(Buffer.buffer(msg), ctx.channel().hashCode());
		} catch (Exception e) {
			throw e;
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
