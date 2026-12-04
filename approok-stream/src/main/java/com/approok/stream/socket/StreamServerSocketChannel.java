package com.approok.stream.socket;

import java.nio.channels.SocketChannel;
import java.util.List;

import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.internal.SocketUtils;

/** Netty server channel that wraps accepted NIO sockets as {@link ChainLinkSocket} instances. */
public class StreamServerSocketChannel extends NioServerSocketChannel {

	/** Creates a stream server socket channel with default field values. */
	public StreamServerSocketChannel() {
	}

	/**
	 * Accepts at most one connection and appends its stream socket to the output list. If wrapping
	 * fails, closes the accepted channel before returning.
	 *
	 * @param buf output for accepted sockets
	 * @return one when a socket was appended, or zero otherwise
	 * @throws Exception if accepting a socket fails
	 */
	@Override
	protected int doReadMessages(List<Object> buf) throws Exception {
		SocketChannel ch = SocketUtils.accept(javaChannel());

		try {
			if (ch != null) {
				buf.add(new ChainLinkSocket(this, ch));
				return 1;
			}
		} catch (Throwable t) {
			t.printStackTrace();

			try {
				ch.close();
			} catch (Throwable t2) {
				t2.printStackTrace();
			}
		}

		return 0;
	}
}
