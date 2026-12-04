package com.approok.stream.socket;

import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.core.socket.tcp.AbstractClientHandlerAdapter;

import io.netty.channel.ChannelHandlerContext;

/**
 * Adapts decoded Netty byte arrays to the stream client's {@link ChainLinkSocket}.
 * Use the factory to bind a socket and connection promise before pipeline installation.
 */
public class StreamClientHandlerAdapter extends AbstractClientHandlerAdapter<ChainLinkSocket> {

	/** Socket that processes decoded inbound bytes. */
	protected ChainLinkSocket mSocket;
	/** Promise settled by the connection lifecycle. */
	protected Promise<ChainLinkSocket> mConnectHandler;

	/** Creates an unbound adapter. Use the factory for a pipeline-ready instance. */
	public StreamClientHandlerAdapter() {

	}

	/**
	 * Creates a bound handler for a client pipeline.
	 *
	 * @param connectHandler connection promise used by the parent adapter
	 * @param socket socket receiving decoded bytes
	 * @return configured channel handler
	 */
	public static StreamClientHandlerAdapter create(Promise<ChainLinkSocket> connectHandler, ChainLinkSocket socket) {
		StreamClientHandlerAdapter adapter = new StreamClientHandlerAdapter();
		adapter.mSocket = socket;
		adapter.mConnectHandler = connectHandler;
		return adapter;
	}

	/**
	 * Delivers one decoded byte array to the socket's inbound handler.
	 *
	 * @param ctx source channel context
	 * @param msg decoded byte array
	 */
	@Override
	public void channelRead(ChannelHandlerContext ctx, Object msg) {
		getSocket().internalInboundHandler.handle(Buffer.buffer((byte[]) msg), ctx.hashCode());
	}

	@Override
	public ChainLinkSocket getSocket() {
		return mSocket;
	}

	@Override
	public Promise<ChainLinkSocket> getConnectHandler() {
		return mConnectHandler;
	}

}
