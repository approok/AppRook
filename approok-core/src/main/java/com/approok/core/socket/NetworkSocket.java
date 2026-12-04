package com.approok.core.socket;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.AbstractMessage;
import io.netty.channel.ChannelFuture;
import io.netty.channel.socket.SocketChannel;

/**
 * Netty socket channel with typed inbound messages and AppRook write overloads.
 * Install the handlers before the relevant connection events. The concrete channel
 * controls callback dispatch and outbound framing.
 * @param <T> inbound message type
 */
public interface NetworkSocket<T> extends SocketChannel {

	/**
	 * Registers the incoming message callback.
	 * @param handler message consumer
	 * @return this socket
	 */
	NetworkSocket<T> handler(Handler<T> handler);

	/**
	 * Registers a callback for errors observed by the channel adapter.
	 * @param handler error consumer
	 * @return this socket
	 */
	NetworkSocket<T> onExceptionCaught(Handler<Throwable> handler);

	/**
	 * Registers a callback for channel closure.
	 * @param handler callback receiving the closed socket
	 * @return this socket
	 */
	NetworkSocket<T> onConnectionClosed(Handler<NetworkSocket<T>> handler);

	/** {@return the handler result} */
	Handler<T> handler();

	/** {@return the connection closed result} */
	Handler<NetworkSocket<T>> connectionClosed();

	/** {@return the exception caught result} */
	Handler<Throwable> exceptionCaught();

	/**
	 * Writes the supplied data to the configured destination.
	 *
	 * @param msg message text
	 * @return future representing the operation outcome
	 */
	public ChannelFuture write(String msg);

	/**
	 * Writes the supplied data to the configured destination.
	 *
	 * @param msg message to process
	 * @return future representing the operation outcome
	 */
	public ChannelFuture write(Buffer msg);

	/**
	 * Writes the supplied data to the configured destination.
	 *
	 * @param msg message to process
	 * @return future representing the operation outcome
	 */
	public ChannelFuture write(AbstractMessage msg);

	/**
	 * Writes the supplied data and requests an immediate flush.
	 *
	 * @param msg outbound data to write
	 * @return future for the write outcome
	 */
	public ChannelFuture writeAndFlush(String msg);

	/**
	 * Writes the supplied data and requests an immediate flush.
	 *
	 * @param msg outbound data to write
	 * @return future for the write outcome
	 */
	public ChannelFuture writeAndFlush(Buffer msg);

	/**
	 * Writes the supplied data and requests an immediate flush.
	 *
	 * @param msg outbound data to write
	 * @return future for the write outcome
	 */
	public ChannelFuture writeAndFlush(AbstractInteractMessage msg);

}
