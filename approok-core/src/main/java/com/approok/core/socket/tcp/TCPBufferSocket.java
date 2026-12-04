package com.approok.core.socket.tcp;

import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.AbstractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import io.netty.channel.ChannelFuture;

import java.nio.channels.SocketChannel;

/**
 * TCP socket that delivers inbound data to its handler as buffers.
 *
 * @param <T> the value type
 */
public class TCPBufferSocket<T> extends AbstractNetworkSocket<Buffer> {

	/** Creates a TCP buffer socket with default field values. */
	public TCPBufferSocket() {

	}

	/**
	 * Creates a TCP buffer socket with the supplied TCP server socket channel and ch.
	 *
	 * @param tcpServerSocketChannel TCP server socket channel for this operation
	 * @param ch ch for this operation
	 */
	public TCPBufferSocket(TCPServerSocketChannel tcpServerSocketChannel, SocketChannel ch) {
		super(tcpServerSocketChannel, ch);
	}


	@Override
	public ChannelFuture write(String msg) {
		return super.write(Buffer.buffer(msg).byteBuf());
	}
	
	@Override
	public ChannelFuture write(Buffer msg) {
		return super.write(msg.byteBuf());
	}
	
	@Override
	public ChannelFuture write(AbstractMessage msg) {
		return null;
	}

	@Override
	public ChannelFuture writeAndFlush(String msg) {
		return super.writeAndFlush(Buffer.buffer(msg).byteBuf());
	}
	
	@Override
	public ChannelFuture writeAndFlush(Buffer msg) {
		return writeAndFlush(msg.byteBuf());
	}

	@Override
	public ChannelFuture writeAndFlush(AbstractInteractMessage msg) {
		return null;
	}





}
