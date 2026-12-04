package com.approok.web.socket;

import java.net.SocketAddress;

import com.approok.web.http.HttpRequest;

import io.netty.channel.ChannelHandlerContext;

/** Holds identity and channel metadata captured for one WebSocket connection. */
public class WebSocketClient {

	private final String id;
	private final String secWebSocketKey;
	private final SocketAddress clientAddress;
	private final ChannelHandlerContext channelHandlerContext;

	/**
	 * Creates a WebSocket client with the supplied identifier, HTTP request and context.
	 *
	 * @param id identifier
	 * @param httpRequest HTTP request
	 * @param ctx context for this operation
	 */
	public WebSocketClient(String id, HttpRequest httpRequest, ChannelHandlerContext ctx) {

		this.id = id;
		this.channelHandlerContext=ctx;
		this.secWebSocketKey = httpRequest.headers().get("Sec-WebSocket-Key");
		this.clientAddress = ctx.channel().remoteAddress();
	}

	/** {@return the identifier} */
	public String getId() {
		return id;
	}

	/** {@return the sec WebSocket key} */
	public String getSecWebSocketKey() {
		return secWebSocketKey;
	}

	/** {@return the client address} */
	public SocketAddress getClientAddress() {
		return clientAddress;
	}

	/** {@return the channel handler context} */
	public ChannelHandlerContext getChannelHandlerContext() {
		return channelHandlerContext;
	}

}
