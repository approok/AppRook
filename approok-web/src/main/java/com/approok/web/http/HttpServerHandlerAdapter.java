package com.approok.web.http;

import com.approok.core.buffer.Buffer;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerHandlerAdapter;
import com.approok.web.HttpUtil;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpDiscoveryServerConfig;

import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.FileUpload;
import io.netty.handler.codec.http.multipart.HttpData;
import io.netty.handler.codec.http.multipart.HttpPostMultipartRequestDecoder;
import io.netty.handler.codec.http.multipart.HttpPostRequestDecoder;
import io.netty.handler.codec.http.multipart.HttpPostRequestDecoder.EndOfDataDecoderException;
import io.netty.handler.codec.http.multipart.HttpPostStandardRequestDecoder;
import io.netty.handler.codec.http.multipart.InterfaceHttpData;

/**
 * Decodes inbound HTTP objects into a request and forwards body events to its body handler before route dispatch.
 */
public class HttpServerHandlerAdapter extends AbstractServerHandlerAdapter<HttpMessageSocket<HttpRequest>, HttpRequest, HttpObject> {

	/** Request. */
	protected com.approok.web.http.HttpRequest mRequest;
	/** Partial content. */
	protected HttpData mPartialContent;
	private long remainingBodyBytes;
	private boolean rejectingBody;

	/**
	 * Creates a HTTP server handler adapter with the supplied server and socket.
	 *
	 * @param server server for this operation
	 * @param socket socket for this operation
	 */
	public HttpServerHandlerAdapter(AbstractServer<HttpMessageSocket<HttpRequest>> server, AbstractNetworkSocket<HttpRequest> socket) {
		super(server, socket);
	}

	@Override
	public void channelActive(ChannelHandlerContext ctx) throws Exception {
		// The Discovery TLS initializer delivers the connection only after the handshake.
		if (getServer().getConfig() instanceof HttpDiscoveryServerConfig listener && listener.isSsl()) return;
		super.channelActive(ctx);
	}

	@Override
	public void channelRegistered(ChannelHandlerContext ctx) throws Exception {
		super.channelRegistered(ctx);
	}

	@Override
	public void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {
		// The 413 response closes this connection after flushing. Ignore already decoded frames.
		if (rejectingBody) return;

		if (msg.decoderResult().isSuccess()) {
			if (msg instanceof HttpRequest) {

				if (mRequest != null) {
					mRequest.reset();
				}
				mRequest = (HttpRequest) msg;
				remainingBodyBytes = Long.MAX_VALUE;

				if (getServer().getConfig().isWebSocketEnabled() && isWebSocketPath(mRequest)) {
					ctx.fireChannelRead(msg);
					return;
				}

				if (isRestEndpoint()) {
					remainingBodyBytes = getServer().getConfig().getMaxBodySize();
					if (io.netty.handler.codec.http.HttpUtil.getContentLength(mRequest, -1L) > remainingBodyBytes) {
						rejectBody(ctx);
						return;
					}
				}

				mRequest.setChannelContext(ctx);
				mRequest.initConnection();
				mRequest.setDefaultBodyHanlder(getServer().getConfig().isUseDefaultBodyHanlder());
				mRequest.setFileUploadDir(getServer().getConfig().getDefaultFileUploadDir());
				if (((HttpRequest) msg).method() == HttpMethod.POST) {
					if (HttpPostRequestDecoder.isMultipart(mRequest)) {
						mRequest.mPostDecoder = new HttpPostMultipartRequestDecoder(mRequest.mFactory, mRequest);
					} else {
						mRequest.mPostDecoder = new HttpPostStandardRequestDecoder(mRequest.mFactory, mRequest);
					}
				}
				
			} else {
				if (msg instanceof HttpContent content) {
					try {
						int bytes = content.content().readableBytes();
						if (bytes > remainingBodyBytes) {
							rejectBody(ctx);
							return;
						}
						remainingBodyBytes -= bytes;
						readContent(content);
						if (msg instanceof LastHttpContent) {
							if (mRequest != null) {
								mRequest.cleanupPostDecoder();
							}
							mRequest = null;
						}
					} catch (Exception e) {
						HttpUtil.endWithErrorMessage(ctx, e.getMessage(), HttpResponseStatus.INTERNAL_SERVER_ERROR);
						ctx.close();
					}
				}
			}
		} else {
			ctx.close();
		}
	}

	private boolean isRestEndpoint() {
		// This adapter also handles auxiliary listeners such as HTTP Discovery.
		return getServer().getContext() instanceof RestAPIApplication rest && rest.webServer() == getServer();
	}

	private void rejectBody(ChannelHandlerContext ctx) {
		rejectingBody = true;
		if (mRequest.getHandler() instanceof DefaultHttpRequestBodyHandler) {
			if (mRequest.getBody() != null) mRequest.getBody().release();
			if (mRequest.getFormData() != null) mRequest.getFormData().values().forEach(Buffer::release);
		}
		mRequest.reset();
		new HttpServerResponse(ctx, mRequest.protocolVersion(), HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, false).end();
		mRequest = null;
	}

	private void readContent(HttpContent content) throws Exception {

		if (HttpPostRequestDecoder.isMultipart(mRequest)) {
			if (mRequest.mPostDecoder != null) {
				mRequest.mPostDecoder.offer(content);
				// Keep parts owned by the decoder until the entire body passes the limit.
				// A late 413 then destroys only this request's temporary data on reset.
				if (!(content instanceof LastHttpContent) && isRestEndpoint()
						&& mRequest.getHandler() instanceof DefaultHttpRequestBodyHandler) return;
				readMultipartChunk(content);
			}

		} else {
			if (mRequest.getHandler() != null) {
				mRequest.getHandler().handler().handle(Buffer.buffer(content.content()));
			}
			if (content instanceof LastHttpContent) {
				if (mRequest.getHandler() != null) {
					mRequest.getHandler().endHandler().handle(null);
				}
			}
		}

	}

	private void readMultipartChunk(HttpContent content) {
		try {
			if (mRequest.mPostDecoder != null) {
				while (mRequest.mPostDecoder.hasNext()) {
					InterfaceHttpData data = mRequest.mPostDecoder.next();
					switch (data.getHttpDataType()) {
					case Attribute:
						final Attribute attr = (Attribute) data;
						mRequest.getHandler().handlerFormAttr().handle(attr);
						break;
					case FileUpload:
						FileUpload fileUpload = (FileUpload) data;
						if (fileUpload.isCompleted()) {
							mRequest.getHandler().handlerFileUpload().handle(fileUpload);
						}
						break;
					default:
						break;
					}
				}
			}
			if (content instanceof LastHttpContent) {
				if (mRequest.getHandler() != null) {
					mRequest.getHandler().endHandler().handle(null);
				}
			}
		} catch (EndOfDataDecoderException e) {
			if (content instanceof LastHttpContent) {
				if (mRequest.getHandler() != null) {
					mRequest.getHandler().endHandler().handle(null);
				}
			}
		} catch (Exception e1) {
			e1.printStackTrace();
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
	public void channelInactive(ChannelHandlerContext ctx) throws Exception {
		if (mRequest != null) {
			mRequest.reset();
		} else {
			ctx.close();
		}
	}

	private boolean isWebSocketPath(HttpRequest req) {
		String websocketPath = getServer().getConfig().getWebSocketConfig().getWebSocketPath();
		String uri = req.uri();
		boolean checkStartUri = uri.startsWith(websocketPath);
		boolean checkNextUri = "/".equals(websocketPath) || checkNextUri(uri, websocketPath);
		return (checkStartUri && checkNextUri);
	}

	private boolean checkNextUri(String uri, String websocketPath) {
		int len = websocketPath.length();
		if (uri.length() > len) {
			char nextUri = uri.charAt(len);
			return nextUri == '/' || nextUri == '?';
		}
		return true;
	}

}
