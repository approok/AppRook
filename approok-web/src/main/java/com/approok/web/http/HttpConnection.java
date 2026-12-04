package com.approok.web.http;

import com.approok.core.socket.SocketAddress;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;

/**
 * Exposes the local and peer addresses of an HTTP connection. Use
 * {@link #connection(ChannelHandlerContext)} to wrap an existing Netty context.
 * An adapter for a different connection must supply the channel and both addresses.
 *
 * @author muharrem ugurelli
 */
public interface HttpConnection {

	/**
	 * Wraps the Netty context as an HTTP connection view.
	 *
	 * @param context Netty handler context for the connection
	 * @return connection that reports the underlying channel and its addresses
	 */
	static HttpConnection connection(ChannelHandlerContext context) {
		return new HttpConnectionImpl(context);
	}

	/**
	 * Returns the Netty handler context for this connection.
	 *
	 * @return handler context
	 */
	public ChannelHandlerContext getChannelHandlerContext();

	/**
	 * Returns the Netty channel carrying this connection.
	 *
	 * @return underlying channel
	 */
	public Channel getChannel();

	/**
	 * Returns the address bound on this side of the connection.
	 *
	 * @return local socket address
	 */
	public SocketAddress localAddress();

	/**
	 * Returns the peer address for this connection.
	 *
	 * @return remote socket address
	 */
	public SocketAddress remoteAddress();
}
