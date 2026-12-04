package com.approok.core.socket.tcp;

import com.approok.core.async.Promise;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.AbstractNetworkSocket;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.ssl.SslHandshakeCompletionEvent;

/**
 * Base Netty handler for TCP client channel events.
 *
 * @param <T> the value type
 */
public abstract class AbstractClientHandlerAdapter<T extends AbstractNetworkSocket<AbstractInteractMessage>> extends ChannelInboundHandlerAdapter {

	/** Creates the base adapter before a concrete client supplies its socket. */
	public AbstractClientHandlerAdapter() {
	}

	/** {@return the socket} */
	public abstract T getSocket();

	/** {@return the connect handler} */
	public abstract Promise<T> getConnectHandler();

	@Override
	public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {
		if (evt instanceof SslHandshakeCompletionEvent) {
			if (!((SslHandshakeCompletionEvent) evt).isSuccess()) {
				if (getSocket().exceptionCaught() != null) {
					getSocket().exceptionCaught().handle(((SslHandshakeCompletionEvent) evt).cause());
				}
			}
		}
	}

	@SuppressWarnings("unchecked")
	@Override
	public void channelActive(ChannelHandlerContext ctx) {
		try {
			T messageSocket = (T) ctx.channel();
			messageSocket.setContext(getSocket().getContext());
			getConnectHandler().tryComplete((T) messageSocket);
		} catch (Exception e) {
			e.printStackTrace();
		}
	}

	@Override
	public void channelInactive(ChannelHandlerContext ctx) throws Exception {
		if (((AbstractMessageSocket) ctx.channel()).connectionClosed() != null) {
			((AbstractMessageSocket) ctx.channel()).connectionClosed().handle(getSocket());
		}
	}


	@Override
	public void channelReadComplete(ChannelHandlerContext ctx) {
		ctx.flush();
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
		cause.printStackTrace();
		if (getSocket().exceptionCaught() != null) {
			getSocket().exceptionCaught().handle(cause);
		}
		ctx.close();
	}

}
