package com.approok.web.http;

import com.approok.core.async.Promise;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;

/**
 * Handles decoded HTTP client response events, associates them with the client socket, and reports connection exceptions.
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

			socket.handler().handle(mHttpServerResponse);

		}
		if (msg instanceof HttpContent) {
			HttpContent content = (HttpContent) msg;
			if (mHttpServerResponse == null) {
				// Unexpected frame order (HttpContent before HttpResponse) — upstream
				// misbehaving or pipeline was reset. Close the channel; the proxy layer
				// will treat this as a connect failure and invalidate the socket.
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

	/** {@return the socket} */
	public HttpMessageSocket<HttpServerResponse> getScoket() {
		return socket;
	}

}
