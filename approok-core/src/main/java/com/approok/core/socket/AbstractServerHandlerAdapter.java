package com.approok.core.socket;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelId;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.SocketChannel;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Base Netty handler for processing input on an accepted server connection.
 *
 * @param <S> the S type
 * @param <M> the M type
 * @param <C> the C type
 */
public abstract class AbstractServerHandlerAdapter<S, M, C> extends SimpleChannelInboundHandler<C> {

	/** Server. */
	protected AbstractServer<S> mServer;
	/** Socket. */
	protected AbstractNetworkSocket<M> mSocket;
	private final Map<ChannelId, SocketChannel> clietns;

	/**
	 * Creates a server handler adapter with the supplied server and socket.
	 *
	 * @param server server for this operation
	 * @param socket socket for this operation
	 */
	public AbstractServerHandlerAdapter(AbstractServer<S> server, AbstractNetworkSocket<M> socket) {
		this.mServer = server;
		this.mSocket = socket;
		this.clietns = new LinkedHashMap<ChannelId, SocketChannel>();
	}

	@Override
	public void handlerAdded(ChannelHandlerContext ctx) throws Exception {
		super.handlerAdded(ctx);
	}

	@SuppressWarnings("unchecked")
	@Override
	public void channelInactive(ChannelHandlerContext ctx) throws Exception {
		if (mServer.clientClosed != null) {
			mServer.clientClosed.handle((S) mSocket);
		}
	}

	@Override
	public void channelActive(ChannelHandlerContext ctx) throws Exception {
		if (mServer.clientConnected != null) {
			mServer.clientConnected.handle((S) mSocket);
		}
	}

	@Override
	public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
		ctx.flush();
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
		if (mSocket.exceptionCaught() != null) {
			mSocket.exceptionCaught().handle(cause);
		}
		ctx.close();
	}

	/** {@return the socket} */
	public AbstractNetworkSocket<M> getSocket() {
		return mSocket;
	}

	/** {@return the server} */
	public AbstractServer<S> getServer() {
		return mServer;
	}

	/** {@return the clietns} */
	public Map<ChannelId, SocketChannel> getClietns() {
		return clietns;
	}

}
