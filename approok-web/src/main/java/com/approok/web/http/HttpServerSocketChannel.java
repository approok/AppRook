package com.approok.web.http;

import java.nio.channels.SocketChannel;
import java.util.List;

import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.internal.SocketUtils;

/** Netty listener channel that wraps accepted NIO connections as AppRook HTTP sockets. */
public class HttpServerSocketChannel extends NioServerSocketChannel {

	/** Creates a HTTP server socket channel with default field values. */
	public HttpServerSocketChannel() {
	}

	@Override
	protected int doReadMessages(List<Object> buf) throws Exception {
		SocketChannel ch = SocketUtils.accept(javaChannel());

		try {
			if (ch != null) {
				buf.add(new HttpMessageSocket<Void>(this, ch));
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
