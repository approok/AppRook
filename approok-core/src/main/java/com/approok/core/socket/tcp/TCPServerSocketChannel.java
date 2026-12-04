package com.approok.core.socket.tcp;

import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.util.internal.SocketUtils;

import java.nio.channels.SocketChannel;
import java.util.List;

/** Netty server channel that creates AppRook sockets for accepted TCP connections. */
public class TCPServerSocketChannel extends NioServerSocketChannel {

	/** Creates the listening channel for AppRook TCP connections. */
	public TCPServerSocketChannel() {
	}

	@Override
	protected int doReadMessages(List<Object> buf) throws Exception {
		SocketChannel ch = SocketUtils.accept(javaChannel());

		try {
			if (ch != null) { 
				buf.add(new TCPMessageSocket(this, ch));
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
