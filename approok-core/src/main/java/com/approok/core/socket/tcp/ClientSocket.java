package com.approok.core.socket.tcp;

import com.approok.core.async.Promise;
import com.approok.core.socket.AbstractNetworkSocket;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;

/**
 * Client-side contract for connecting to and working with a network socket.
 *
 * @param <T> the value type
 */
public interface ClientSocket<T extends AbstractNetworkSocket<T>> {	
	
	/**
	 * Returns the initializer.
	 *
	 * @param connectHandler connect handler for this operation
	 * @return the initializer
	 */
	public ChannelHandler getInitializer(Promise<T> connectHandler);

	/** {@return the channel class} */
	public Class<? extends Channel> getChannelClass();
}
