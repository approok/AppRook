package com.approok.web.socket;

import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonMappingException;
import com.approok.core.Context;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.web.http.HttpServer;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.http.websocketx.CloseWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame;
import io.netty.handler.codec.http.websocketx.PongWebSocketFrame;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketFrame;

/**
 * Handles inbound WebSocket frames after an upgrade and dispatches subscription or request actions to the application.
 */
public class WebSocketFrameHandler extends SimpleChannelInboundHandler<WebSocketFrame> {

	private final HttpServer httpServer;

	/**
	 * Creates a WebSocket frame handler with the supplied HTTP server.
	 *
	 * @param httpServer HTTP server for this operation
	 */
	public WebSocketFrameHandler(HttpServer httpServer) {
		this.httpServer = httpServer;
	}

	@Override
	public void channelActive(ChannelHandlerContext ctx) throws Exception {
		super.channelActive(ctx);
	}

	@Override
	public void channelInactive(ChannelHandlerContext ctx) throws Exception {
		super.channelInactive(ctx);
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
		super.exceptionCaught(ctx, cause);
	}

	@Override
	protected void channelRead0(ChannelHandlerContext ctx, WebSocketFrame frame) throws Exception {

		if (frame instanceof PingWebSocketFrame) {
			ctx.write(new PongWebSocketFrame(frame.content().retain()));
			return;
		}

		if (frame instanceof CloseWebSocketFrame) {
			ctx.close();
			return;
		}

		if (frame instanceof TextWebSocketFrame) {
			String rawRequestBody = ((TextWebSocketFrame) frame).text();

			try {
				JsonObject request = new JsonObject(rawRequestBody);
				if (!request.containsKey("action")) {
					throw new Exception("<action> field must be declared!");
				}

				if (!request.containsKey("body")) {
					throw new Exception("<body> field must be declared!");
				}

				SocketAction socketAction = SocketAction.of(request.getString("action"));

				switch (socketAction) {
				case REGISTER_EVENT:

					if (!request.containsKey("topic")) {
						throw new Exception("REGISTER_EVENT request must be include  <topic> field!");
					}

					String topic = request.containsKey("key")
							? request.getString("topic") + "-" + request.getString("key")
							: request.getString("topic");
					getHttpServer().getWebSocketManager().registerConsumrer(topic, ctx.channel().remoteAddress().hashCode());

					if (request.containsKey("key")) {
						ctx.channel().writeAndFlush(new TextWebSocketFrame("Event <" + request.getString("topic")
								+ "> successfully registered with key:" + request.getString("key")));
					} else {
						ctx.channel().writeAndFlush(new TextWebSocketFrame(
								"Event <" + request.getString("topic") + "> successfully registered."));
					}

					break;
					case REQUEST:
						if (!request.containsKey("topic")) {
							throw new Exception("REQUEST  must be include  <topic> field!");
						}
						
						if (!request.containsKey("body")) {
							throw new Exception("REQUEST  must be include <body> object as a Json!");
						}
						
						getHttpServer().getWebSocketManager().request(ctx.channel().remoteAddress().hashCode(),request.getString("topic"), request.getJsonObject("body"));
												
						break;
					
				default:
					break;

				}

			} catch (JsonParseException | JsonMappingException | JsonDecodeException e) {
				ctx.channel().writeAndFlush(
						new TextWebSocketFrame("Invalid message format, MEssage Body must be a Json Object"));

			} catch (Exception e) {
				ctx.channel().writeAndFlush(new TextWebSocketFrame(e.getMessage()));
			}

		}

	}

	/** {@return the HTTP server} */
	public HttpServer getHttpServer() {
		return httpServer;
	}

	/** {@return the hosting AppRook context} */
	public Context context() {
		return getHttpServer().getContext();
	}

}
