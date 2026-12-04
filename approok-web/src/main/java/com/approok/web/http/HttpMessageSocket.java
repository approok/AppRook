package com.approok.web.http;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.AbstractMessage;
import com.approok.core.socket.AbstractNetworkSocket;

import io.netty.channel.ChannelFuture;

/**
 * Netty socket used by AppRook HTTP pipelines. Use the transport pipeline to send HTTP messages and body objects.
 *
 * @param <T> type dispatched to the socket's receive handler
 */
public class HttpMessageSocket<T> extends AbstractNetworkSocket<T> {

	/** Creates an outbound-capable HTTP socket before pipeline setup. */
	public HttpMessageSocket() {
	}

	/**
	 * Wraps an accepted NIO socket as an HTTP child channel.
	 *
	 * @param httpServerSocketChannel accepting parent channel
	 * @param ch accepted NIO socket
	 */
	public HttpMessageSocket(HttpServerSocketChannel httpServerSocketChannel, java.nio.channels.SocketChannel ch) {
		super(httpServerSocketChannel, ch);
	}

	@Override
	public ChannelFuture write(Object msg) {
		return super.write(msg);
	}

	@Override
	public ChannelFuture write(String msg) {
		return write(Buffer.buffer(msg));
	}

	@Override
	public ChannelFuture write(Buffer msg) {
		return write(msg.byteBuf());
	}

	@Override
	public ChannelFuture write(AbstractMessage msg) {
		return write(msg.toBuffer());
	}

	/**
	 * This raw string operation is unsupported by the HTTP socket.
	 *
	 * @param msg raw text
	 * @return no result because the operation throws
	 * @throws RuntimeException whenever invoked
	 */
	@Override
	public ChannelFuture writeAndFlush(String msg) {
		throw new RuntimeException("Operation not supported");
	}

	@Override
	public ChannelFuture writeAndFlush(Buffer msg) {
		return writeAndFlush(msg.byteBuf());
	}

	/**
	 * Interactive-message flushing is unsupported by the HTTP socket.
	 *
	 * @param msg interactive message
	 * @return no result because the operation throws
	 * @throws RuntimeException whenever invoked
	 */
	@Override
	public ChannelFuture writeAndFlush(AbstractInteractMessage msg) {
		throw new RuntimeException("Operation not supported");
	}

}
