package com.approok.core.socket;

import com.approok.core.Context;
import com.approok.core.async.Handler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;

/**
 * Base Netty socket channel with AppRook connection state and message handling.
 *
 * @param <T> the value type
 */
public abstract class AbstractNetworkSocket<T> extends NioSocketChannel implements NetworkSocket<T> {

	private Context context;

	private volatile Handler<T> handler;
	private volatile Handler<T> healthCheckHandler;
	private volatile Handler<Throwable> exceptionHandler;
	private volatile Handler<NetworkSocket<T>> closeHandler;
	
	/** Creates a network socket with default field values. */
	public AbstractNetworkSocket() {
	}
	
	/**
	 * Creates a network socket with the supplied socket channel and ch.
	 *
	 * @param socketChannel socket channel for this operation
	 * @param ch ch for this operation
	 */
	public AbstractNetworkSocket(NioServerSocketChannel socketChannel, java.nio.channels.SocketChannel ch) {
		super(socketChannel, ch);
	}
	
	/** {@return the handler} */
	public Handler<T> getHandler() {
		return handler;
	}

	
	@Override
	public Handler<NetworkSocket<T>> connectionClosed() {
		return closeHandler;
	}

	@Override
	public Handler<Throwable> exceptionCaught() {
		return exceptionHandler;
	}

	@Override
	public NetworkSocket<T> handler(Handler<T> handler) {
		this.handler = handler;
		return this;
	}

	@Override
	public NetworkSocket<T> onExceptionCaught(Handler<Throwable> handler) {
		this.exceptionHandler = handler;
		return this;
	}

	@Override
	public NetworkSocket<T> onConnectionClosed(Handler<NetworkSocket<T>> handler) {
		this.closeHandler = handler;
		return this;
	}

	@Override
	public Handler<T> handler() {
		return handler;
	}

	/** {@return the context} */
	public Context getContext() {
		return context;
	}

	/**
	 * Sets the context.
	 *
	 * @param context new context
	 */
	public void setContext(Context context) {
		this.context = context;
	}

	/** {@return the health check handler} */
	public Handler<T> onHealthCheckHandler() {
		return healthCheckHandler;
	}

	/**
	 * Sets the health check handler.
	 *
	 * @param healthCheckHandler callback for the health check event
	 */
	public void onHealthCheckHandler(Handler<T> healthCheckHandler) {
		this.healthCheckHandler = healthCheckHandler;
	}


}
