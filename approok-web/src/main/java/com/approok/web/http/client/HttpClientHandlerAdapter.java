package com.approok.web.http.client;

import com.approok.core.async.Promise;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServerResponse;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;

/**
 * Dispatches decoded upstream responses and body events to a client socket. The proxy can reset the handler between sequential leases.
 */
public class HttpClientHandlerAdapter extends SimpleChannelInboundHandler<HttpObject> {

	private final HttpMessageSocket<HttpServerResponse> socket;
	private final Promise<HttpMessageSocket<HttpServerResponse>> connectHandler;
	private HttpServerResponse mHttpServerResponse;


	/**
	 * Creates a HTTP client handler adapter with the supplied connect handler and ch.
	 *
	 * @param connectHandler connect handler for this operation
	 * @param ch ch for this operation
	 */
	public HttpClientHandlerAdapter(Promise<HttpMessageSocket<HttpServerResponse>> connectHandler,
			HttpMessageSocket<HttpServerResponse> ch) {
		this.socket = ch;
		this.connectHandler = connectHandler;
	}

	@Override
	protected void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {
		if (msg instanceof HttpResponse) {

			mHttpServerResponse = new HttpServerResponse(ctx, ((HttpResponse) msg).protocolVersion(),
					((HttpResponse) msg).status(), HttpUtil.isKeepAlive((HttpMessage) msg));

			mHttpServerResponse.headers().add(((HttpResponse) msg).headers());
			mHttpServerResponse.setDecoderResult(msg.decoderResult());

			if (((HttpResponse) msg).status() == HttpResponseStatus.OK
					&& HttpUtil.isTransferEncodingChunked((HttpMessage) msg)) {
				mHttpServerResponse.setChunked(true);
			}

			if (socket.handler() != null) {
				socket.handler().handle(mHttpServerResponse);
			}

		}
		if (msg instanceof HttpContent) {
			HttpContent content = (HttpContent) msg;
			if (mHttpServerResponse == null) {
				ctx.close();
				return;
			}
			mHttpServerResponse.readContentHandler.handle(content);
		}

	}

	@SuppressWarnings("unchecked")
	@Override
	public void channelActive(ChannelHandlerContext ctx) throws Exception {
		super.channelActive(ctx);

		if (connectHandler != null) {
			HttpMessageSocket<HttpServerResponse> messageSocket = (HttpMessageSocket<HttpServerResponse>) ctx.channel();
			messageSocket.setContext(messageSocket.getContext());
			// The bootstrap connect callback may already have settled this promise.
			connectHandler.tryComplete(messageSocket);
		}
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {

		if (socket.exceptionCaught() != null) {
			socket.exceptionCaught().handle(cause);
		} else {
			cause.printStackTrace();
			ctx.close();
		}

	}

	@Override
	public void channelInactive(ChannelHandlerContext ctx) throws Exception {
		mHttpServerResponse = null;

		if (socket.connectionClosed() != null) {
			socket.connectionClosed().handle(socket);
		}

		super.channelInactive(ctx);
	}

	/**
	 * Resets per-exchange state so that a pooled socket reused for a new exchange
	 * does not carry over the previous exchange's response object.
	 *
	 * <p>Called by {@link com.approok.web.http.client.HttpProxyClientPool#clearHandlers}
	 * on the acquire path (inside {@code pollReusable}).  Without this, a late
	 * {@link io.netty.handler.codec.http.HttpContent} frame from the previous
	 * exchange could arrive after the socket is handed to the new exchange and
	 * write into the new exchange's response buffer — corrupting the response
	 * and causing cross-exchange contamination between different upstream ports.
	 */
	public void resetForReuse() {
		mHttpServerResponse = null;
	}

	/** {@return the socket} */
	public HttpMessageSocket<HttpServerResponse> getScoket() {
		return socket;
	}

}
