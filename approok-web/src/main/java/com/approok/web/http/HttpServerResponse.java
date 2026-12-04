package com.approok.web.http;

import static io.netty.handler.codec.http.HttpHeaderNames.CONTENT_LENGTH;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaderValues;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.AsciiString;

/**
 * HTTP response backed by Netty. Configure headers and status before writing content.
 * Use {@link #end()} to flush content once, or {@link #endAndClose()} to request channel
 * closure after the flush.
 */
public class HttpServerResponse extends DefaultFullHttpResponse {

	private final ChannelHandlerContext channelContext;
	private final boolean keepAlive;
	private boolean chunked = false;
	private HttpResponseBodyHandler bodyHandler;
	private boolean closed = false;

	/**
	 * Creates a HTTP server response with the supplied channel context, version, status and keep alive.
	 *
	 * @param channelContext channel context for this operation
	 * @param version version for this operation
	 * @param status status for this operation
	 * @param keepAlive whether keep alive is enabled
	 */
	public HttpServerResponse(ChannelHandlerContext channelContext, HttpVersion version, HttpResponseStatus status,
			boolean keepAlive) {
		super(version, status);
		this.channelContext = channelContext;
		this.keepAlive = keepAlive;
	}

	/** Read content handler. */
	public Handler<HttpContent> readContentHandler = new Handler<HttpContent>() {
		@Override
		public void handle(HttpContent content) {
			try {
				if (channelContext.channel().isActive()) {

					if (bodyHandler != null) {
						if (content.content().readableBytes() > 0) {
							byte[] byteBuf = new byte[content.content().readableBytes()];
							content.content().readBytes(byteBuf);			
							Buffer buffer = Buffer.buffer(byteBuf);
							bodyHandler.handler().handle(buffer);
						}
					}

					if (content instanceof LastHttpContent) {
						if (bodyHandler != null) {
							bodyHandler.endHandler().handle(null);
						}
					}

				} else {
					channelContext.close();
				}
			} catch (Exception e) {
				e.printStackTrace();
				channelContext.close();
			}

		}
	};

	/**
	 * Returns this HTTP server response.
	 *
	 * @param header header for this operation
	 * @param value value to use
	 * @return this HTTP server response
	 */
	public HttpServerResponse putHeader(String header, AsciiString value) {
		headers().set(header, value);
		return this;
	}

	/**
	 * Returns this HTTP server response.
	 *
	 * @param header header for this operation
	 * @param value value to use
	 * @return this HTTP server response
	 */
	public HttpServerResponse putHeader(String header, String value) {
		headers().set(header, value);
		return this;
	}

	/**
	 * Returns this HTTP server response.
	 *
	 * @param headers headers for this operation
	 * @return this HTTP server response
	 */
	public HttpServerResponse putAllHeader(HttpHeaders headers) {
		headers().setAll(headers);
		return this;
	}

	/**
	 * Removes the matching header from this HTTP server response.
	 *
	 * @param header header for this operation
	 */
	public void removeHeader(String header) {
		headers().remove(header);
	}

	@Override
	public HttpServerResponse setStatus(HttpResponseStatus status) {
		return (HttpServerResponse) super.setStatus(status);
	}

	/**
	 * Copies bytes into the response content while the channel is active. The caller
	 * retains ownership of the input buffer.
	 * @param msg source bytes
	 * @return the response's content buffer
	 */
	public ByteBuf write(Buffer msg) {
		try {

			if (channelContext.channel().isActive()) {
				return content().writeBytes(msg.getBytes());
			} else {
				channelContext.close();
				return content();
			}

		} catch (Exception e) {
			channelContext.close();
			return content();
		}

	}

	/**
	 * Writes the response to the channel asynchronously without blocking the I/O thread.
	 *
	 * @param forceClose if true, closes the channel after flush regardless of keep-alive
	 * @return the {@link ChannelFuture} of the write+flush operation, never {@code null}
	 */
	private ChannelFuture end(boolean forceClose) {
		if (!getChannelContext().channel().isOpen()) {
			return getChannelContext().channel().newFailedFuture(
					new IllegalStateException("Channel is already closed"));
		}
		headers().setInt(CONTENT_LENGTH, content().readableBytes());
		boolean close = !isKeepAlive() || forceClose || status().code() != HttpResponseStatus.OK.code()
				|| headers().containsValue(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE, true);
		// Advertise the same persistence decision that is applied after flushing.
		// Otherwise a gateway can lease this closed connection for the next POST.
		io.netty.handler.codec.http.HttpUtil.setKeepAlive(this, !close);
		closed = true;
		ChannelFuture writeFuture = getChannelContext().writeAndFlush(this);
		if (close) {
			writeFuture.addListener(ChannelFutureListener.CLOSE);
		}
		return writeFuture;
	}

	/**
	 * Ends the response asynchronously.
	 * <p>
	 * The channel is kept open if keep-alive is enabled and the status is {@code 200 OK}.
	 *
	 * @return the {@link ChannelFuture} of the write+flush operation
	 */
	public ChannelFuture end() {
		return end(false);
	}

	/**
	 * Ends the response and forces the channel to close after the flush,
	 * regardless of keep-alive settings.
	 *
	 * @return the {@link ChannelFuture} of the write+flush operation
	 */
	public ChannelFuture endAndClose() {
		return end(true);
	}

	/** {@return whether keep alive is set} */
	public boolean isKeepAlive() {
		return keepAlive;
	}

	/** {@return the channel context} */
	public ChannelHandlerContext getChannelContext() {
		return channelContext;
	}

	/** {@return whether chunked is set} */
	public boolean isChunked() {
		return chunked;
	}

	/** {@return the body handler} */
	public HttpResponseBodyHandler bodyHandler() {
		return bodyHandler;
	}

	/**
	 * Sets the body handler.
	 *
	 * @param bodyHandler body handler for this operation
	 */
	public void bodyHandler(HttpResponseBodyHandler bodyHandler) {
		this.bodyHandler = bodyHandler;
	}

	/** {@return the closed} */
	public boolean closed() {
		return closed;
	}

	/**
	 * Sets the closed.
	 *
	 * @param closed whether closed is enabled
	 */
	public void closed(boolean closed) {
		this.closed = closed;
	}

	/**
	 * Sets the chunked.
	 *
	 * @param chunked new chunked
	 */
	public void setChunked(boolean chunked) {
		this.chunked = chunked;
	}

}
