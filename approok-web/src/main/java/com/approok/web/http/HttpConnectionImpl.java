package com.approok.web.http;

import java.net.InetSocketAddress;

import com.approok.core.socket.SocketAddress;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;

/**
 * Adapts a Netty handler context to an HTTP connection. Local and remote addresses come from
 * the underlying channel.
 */
public class HttpConnectionImpl implements HttpConnection {

	private ChannelHandlerContext ctx;

	/**
	 * Binds connection metadata to the supplied Netty context.
	 *
	 * @param ctx handler context hosting the connection
	 */
	public HttpConnectionImpl(ChannelHandlerContext ctx) {
		this.ctx = ctx;
	}

	@Override
	public ChannelHandlerContext getChannelHandlerContext() {
		return ctx;
	}

	@Override
	public Channel getChannel() {
		return ctx.channel();
	}

	@Override
	public SocketAddress localAddress() {
		return SocketAddress.inetSocketAddress((InetSocketAddress) ctx.channel().localAddress());
	}

	@Override
	public SocketAddress remoteAddress() {
		return SocketAddress.inetSocketAddress((InetSocketAddress) ctx.channel().remoteAddress());
	}

}
