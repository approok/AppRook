package com.approok.web.socket;

import java.util.stream.Collectors;

import com.approok.core.app.WiApplication;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerHandlerAdapter;
import com.approok.core.utils.AppRookUUID;
import com.approok.security.Token;
import com.approok.web.WebSecurity;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.HttpPath;
import com.approok.web.http.route.HttpRoute;

import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.multipart.HttpData;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;

/**
 * Processes HTTP requests for WebSocket upgrade and installs the frame handler after an accepted handshake.
 */
public class HttpWebSocketHandlerAdapter extends AbstractServerHandlerAdapter<HttpMessageSocket<HttpRequest>, HttpRequest, HttpObject> {

	/** Request. */
	protected com.approok.web.http.HttpRequest mRequest;
	/** Partial content. */
	protected HttpData mPartialContent;

	/**
	 * Creates a HTTP WebSocket handler adapter with the supplied server and socket.
	 *
	 * @param server server for this operation
	 * @param socket socket for this operation
	 */
	public HttpWebSocketHandlerAdapter(AbstractServer<HttpMessageSocket<HttpRequest>> server, AbstractNetworkSocket<HttpRequest> socket) {
		super(server, socket);
	}

	@Override
	public void channelRegistered(ChannelHandlerContext ctx) throws Exception {
		super.channelRegistered(ctx);
	}
	

	@Override
	public void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {

		if (msg.decoderResult().isSuccess()) {
			if (msg instanceof HttpRequest) {

				if (mRequest != null) {
					mRequest.reset();
				}
				mRequest = (HttpRequest) msg;
				mRequest.setChannelContext(ctx);
				mRequest.initConnection();
				WebSecurity security = WebSecurity.create((WiApplication) getServer().getContext());
				HttpRoutingContext httpRoutingContext = new HttpRoutingContext(mRequest);
				security.checkEndPointAccessPermission(httpRoutingContext, false);
				HttpRoute wsRoute = HttpRoute.route(new HttpPath(getServer().getConfig().getWebSocketConfig().getWebSocketPath(), null, 0, false));
				wsRoute.setAuthorities(getServer().getConfig().getWebSocketConfig().getPermissions().stream().collect(Collectors.joining(",")));
				ctx.pipeline().remove("requestHandler");
				ctx.fireChannelRead(msg);

				security.checkAccessAuthority(wsRoute, mRequest, hndlrCa -> {
					if (hndlrCa.failed()) {
						try {
							ctx.channel().writeAndFlush(new TextWebSocketFrame(hndlrCa.cause().getMessage()));
							ctx.close();
						} catch (Exception e) {
							e.printStackTrace();
							ctx.close();
						}
					} else {
						try {
							if (!hndlrCa.result().getString("status").equals("succeeded")) {
								Token token =(Token) hndlrCa.result().getValue("token");
								ctx.channel().writeAndFlush(new TextWebSocketFrame(token.getExceptionMessage()));
								ctx.close();
							}else {
								getServer().getWebSocketManager().getClients().put(ctx.channel().remoteAddress().hashCode(),
										new WebSocketClient(AppRookUUID.randomUUID().toString(), mRequest, ctx));
							}
							
							
						} catch (Exception e) {
							e.printStackTrace();
							ctx.close();
						}

					}
				});

			}
		} else {
			ctx.close();
		}
	}

	@Override
	public void channelReadComplete(ChannelHandlerContext ctx) throws Exception {
		super.channelReadComplete(ctx);
	}

	@Override
	public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
		if (getSocket().exceptionCaught() != null) {
			getSocket().exceptionCaught().handle(cause);
		} else {
			getSocket().close();
		}
	}

	@Override
	public HttpServer getServer() {
		return (HttpServer) super.getServer();
	}

	@Override
	public void channelActive(ChannelHandlerContext ctx) throws Exception {
		super.channelActive(ctx);

	}

	@Override
	public void channelInactive(ChannelHandlerContext ctx) throws Exception {
		if (mRequest != null) {
			mRequest.reset();
		} else {
			ctx.close();
		}

	}

}
