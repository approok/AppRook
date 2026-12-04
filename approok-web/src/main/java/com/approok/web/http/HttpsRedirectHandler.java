package com.approok.web.http;

import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerHandlerAdapter;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;

/**
 * Sends a permanent HTTPS redirect to the request's Host authority and closes the connection after flushing the response.
 */
public class HttpsRedirectHandler
		extends AbstractServerHandlerAdapter<HttpMessageSocket<HttpRequest>, HttpRequest, HttpObject> {

	/**
	 * Creates a HTTPS redirect handler with the supplied server and socket.
	 *
	 * @param server server for this operation
	 * @param socket socket for this operation
	 */
	public HttpsRedirectHandler(AbstractServer<HttpMessageSocket<HttpRequest>> server,
			AbstractNetworkSocket<HttpRequest> socket) {
		super(server, socket);
	}

	@Override
	protected void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {

		if (msg instanceof HttpRequest) {
			HttpMessage message = (HttpMessage) msg;
			String address = message.headers().get("HOST");

			HttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1,
					HttpResponseStatus.PERMANENT_REDIRECT);
			response.headers().set("LOCATION", "https://" + address);
			ctx.channel().writeAndFlush(response).addListener(ChannelFutureListener.CLOSE);
		}

	}

}
