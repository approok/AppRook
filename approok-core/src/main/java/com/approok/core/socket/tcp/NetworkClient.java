package com.approok.core.socket.tcp;

import com.approok.core.async.Promise;
import com.approok.core.socket.AbstractNetworkSocket;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;

/**
 * Factory hooks for a Netty TCP client. The connection initializer binds a channel
 * to a typed socket and reports the connection result through the supplied promise.
 * @param <T> socket type returned by the client
 * @param <E> message type handled by the socket
 */
public interface NetworkClient<T extends AbstractNetworkSocket<E>, E> {

	/**
	 * Builds the channel handler that initializes a new connection.
	 * @param connectHandler promise to signal when the typed socket is ready
	 * @return channel initializer
	 */
	public ChannelHandler getChannelInitializer(Promise<T> connectHandler);

	/** {@return the Netty channel class selected for outgoing connections} */
	public Class<? extends Channel> getSocketClass();

	/**
	 * Starts the client's reconnect cycle with its current settings.
	 * @param remainingConnectAttempts remaining attempt count
	 */
	public void startReconnectCycle(int remainingConnectAttempts);

}
