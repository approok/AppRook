package com.approok.web.http;

import java.net.URI;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Map.Entry;
import java.util.concurrent.CompletableFuture;

import com.approok.core.buffer.Buffer;

import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.QueryStringDecoder;
import io.netty.handler.codec.http.multipart.DefaultHttpDataFactory;
import io.netty.handler.codec.http.multipart.InterfaceHttpData;
import io.netty.handler.codec.http.multipart.InterfaceHttpPostRequestDecoder;

/**
 * Incoming or outgoing HTTP request envelope. HTTP body handlers populate its body
 * and form information. Keep the request within its processing lifecycle.
 */
public class HttpRequest extends DefaultHttpRequest {
    private String serverTraceparent;
    private boolean proxyManaged, proxyFinished;
    private Runnable routeReservation;

    /** {@return the active server span's traceparent when tracing is enabled} */
    public String getServerTraceparent() { return serverTraceparent; }

    void setServerTraceparent(String traceparent) { serverTraceparent = traceparent; }

    synchronized boolean hasRouteReservation() { return routeReservation != null; }

    /** Sets the proxy managed. */
    public synchronized void beginProxyExchange() { proxyManaged = true; }
    /** {@return whether proxy managed is set} */
    public synchronized boolean isProxyManaged() { return proxyManaged; }
    /**
     * Returns whether the operation succeeded.
     *
     * @param reservation reservation for this operation
     * @return whether the operation succeeded
     */
    public synchronized boolean attachRouteReservation(Runnable reservation) {
        if (proxyFinished || routeReservation != null) { reservation.run(); return false; }
        routeReservation = reservation;
        return true;
    }
    /**
     * Detaches the current route reservation and optionally marks proxy handling as finished. The caller runs the returned action to release the reservation.
     *
     * @param finished whether to mark proxy handling as finished
     * @return release action, or a no-op when there was no reservation
     */
    public synchronized Runnable detachRouteReservation(boolean finished) {
        proxyFinished |= finished;
        Runnable reservation = routeReservation;
        routeReservation = null;
        return reservation == null ? () -> {} : reservation;
    }

	
	/** HTTP basic auth prefix. */
	public static final String HTTP_BASIC_AUTH_PREFIX="Basic ";
	/** HTTP bearer token auth prefix. */
	public static final String HTTP_BEARER_TOKEN_AUTH_PREFIX="Bearer ";
	
	/** Post decoder. */
	protected InterfaceHttpPostRequestDecoder mPostDecoder = null;
	/** Factory. */
	protected final DefaultHttpDataFactory mFactory = new DefaultHttpDataFactory(DefaultHttpDataFactory.MAXSIZE);
	private ChannelHandlerContext channelContext;

	/**
	 * Signals that all inbound body chunks have been fully received.
	 * <p>
	 * Replaces the old {@code boolean readComplated + wait/notifyAll} mechanism.
	 * Callers must attach a callback via {@link #onReadCompleted()} instead of
	 * blocking the calling thread with the deprecated {@link #isReadComplated()}.
	 */
	private final CompletableFuture<Void> readCompletedFuture = new CompletableFuture<>();

	private Buffer body;
	private URI URI;
	private Map<String, String> params;
	private Map<String, Buffer> formData;
	private boolean defaultBodyHanlder = true;
	private Path fileUploadDir;
	private HttpMessageBodyHandler handler;
	private HttpConnection connection;

	/**
	 * Creates a HTTP request with the supplied HTTP version, method, URI and validate headers.
	 *
	 * @param httpVersion HTTP version for this operation
	 * @param method method for this operation
	 * @param uri URI for this operation
	 * @param validateHeaders whether validate headers is enabled
	 */
	public HttpRequest(HttpVersion httpVersion, HttpMethod method, String uri, boolean validateHeaders) {
		super(httpVersion, method, uri, validateHeaders);
		try {
			this.URI = new URI(uri()).normalize();
			readParams();
			if (isDefaultBodyHanlder()) {
				handler(new DefaultHttpRequestBodyHandler(this));
			}

		} catch (Exception e) {
			this.params = null;
			e.printStackTrace();
		}
	}

	/** Sets the connection. */
	public void initConnection() {
		this.connection = HttpConnection.connection(channelContext);
	}

	/** {@return the origin} */
	public String getOrigin() {
		return headers().get(HttpHeaderNames.ORIGIN);
	}

	/** {@return whether keep alive is set} */
	public boolean isKeepAlive() {
		return HttpUtil.isKeepAlive(this);
	}

	/** Resets this HTTP request. */
	public void reset() {
		try {
			cleanupPostDecoder();
		} catch (Exception e) {
			e.printStackTrace();
		} finally {
			if (params != null) {
				params.clear();
			}
			if (formData != null) {
				formData.clear();
			}
		}
	}

	/**
	 * Releases request decoder resources, including available multipart data, and clears the current decoder reference.
	 */
	public void cleanupPostDecoder() {
		InterfaceHttpPostRequestDecoder decoder = this.mPostDecoder;
		try {
			if (decoder != null) {
				// If the connection is closed while still parsing multipart/form-data,
				// getBodyHttpDatas() can throw NotEnoughDataDecoderException.
				try {
					for (InterfaceHttpData httpData : decoder.getBodyHttpDatas()) {
						if (httpData != null) {
							httpData.release();
							mFactory.removeHttpDataFromClean(this, httpData);
						}
					}
				} catch (Exception ignore) {
					// Best-effort cleanup; decoder.destroy() below will handle remaining resources.
				}
				try {
					decoder.destroy();
				} catch (Exception ignore) {
					// ignore
				}
				try {
					mFactory.cleanAllHttpData();
				} catch (Exception ignore) {
					// ignore
				}
			}
		} finally {
			this.mPostDecoder = null;
		}
	}

	@Override
	public String toString() {
		return "[uri=" + uri() + ", method=" + method() + "]";
	}

	/** {@return the URI} */
	public URI getURI() {
		return URI;
	}

	@Override
	public HttpRequest setUri(String uri) {
		java.net.URI parsed = java.net.URI.create(uri).normalize();
		super.setUri(uri);
		this.URI = parsed;
		if (params != null) params.clear();
		readParams();
		return this;
	}

	/** {@return the parameters supplied by the caller} */
	public Map<String, String> params() {
		return params;
	}

	/**
	 * Tests whether the param is present.
	 *
	 * @param param param for this operation
	 * @return whether the param is present
	 */
	public boolean hasParam(Object param) {
		return params == null ? false : params.containsKey(param);
	}

	/**
	 * Returns the param.
	 *
	 * @param param param for this operation
	 * @return the param
	 */
	public String getParam(String param) {
		return params.get(param);
	}

	/** Reads the params. */
	public void readParams() {

		if (params == null) {
			params = new HashMap<String, String>();
		}

		for (Entry<String, List<String>> param : new QueryStringDecoder(uri()).parameters().entrySet()) {
			params.put(param.getKey(), param.getValue() != null ? param.getValue().get(0) : null);
		}

	}

	/** {@return the content type} */
	public String contentType() {
		return headers().contains(HttpHeaderNames.CONTENT_TYPE) ? headers().get(HttpHeaderNames.CONTENT_TYPE) : null;
	}
	

	/** {@return the channel context} */
	public ChannelHandlerContext getSocket() {
		return channelContext;
	}

	/** {@return the HTTP message socket} */
	@SuppressWarnings("unchecked")
	public HttpMessageSocket<HttpRequest> getHttpMessageSocket() {
		return (HttpMessageSocket<HttpRequest>) channelContext.channel();
	}

	/**
	 * Sets the channel context.
	 *
	 * @param channelContext new channel context
	 */
	public void setChannelContext(ChannelHandlerContext channelContext) {
		this.channelContext = channelContext;
	}

	/**
	 * Returns a {@link CompletableFuture} that completes when all inbound body
	 * chunks have been fully received (i.e. {@link #completeRead()} has been called).
	 * <p>
	 * Attach an async callback instead of blocking the calling thread:
	 * <pre>{@code
	 * request.onReadCompleted().thenAccept(v -> {
	 *     // safe to read body here, runs on the completing thread (I/O worker)
	 * });
	 * }</pre>
	 *
	 * @return future that completes with {@code null} on read completion,
	 *         never {@code null} itself
	 */
	public CompletableFuture<Void> onReadCompleted() {
		return readCompletedFuture;
	}

	/**
	 * Returns {@code true} if all body chunks have already been received
	 * (non-blocking, instant check).
	 *
	 * @return {@code true} if read is complete
	 */
	public boolean isReadCompleted() {
		return readCompletedFuture.isDone();
	}

	/**
	 * Signals that all inbound body chunks have been fully received.
	 * <p>
	 * Must be called exactly once, from the I/O thread that processed the last
	 * {@link io.netty.handler.codec.http.LastHttpContent} chunk.
	 * Idempotent — subsequent calls are silently ignored.
	 */
	public void completeRead() {
		readCompletedFuture.complete(null);
	}

	// -------------------------------------------------------------------------
	// Deprecated blocking API — kept for binary compatibility only.
	// Do NOT call these from an I/O or event-loop thread.
	// -------------------------------------------------------------------------

	/**
	 * @return whether read completed is set
	 * @deprecated Blocks the calling thread until read is complete.
	 *             Use {@link #onReadCompleted()} for non-blocking async notification,
	 *             or {@link #isReadCompleted()} for a non-blocking status check.
	 */
	@Deprecated(since = "9.3.0", forRemoval = true)
	public synchronized boolean isReadComplated() {
		return isReadCompleted();
	}

	/**
	 * @deprecated Use {@link #completeRead()} instead (fixes the typo too).
	 */
	@Deprecated(since = "9.3.0", forRemoval = true)
	public void complateRead() {
		completeRead();
	}

	/** {@return whether default body hanlder is set} */
	public boolean isDefaultBodyHanlder() {
		return defaultBodyHanlder;
	}

	/**
	 * Sets the default body hanlder.
	 *
	 * @param defaultBodyHanlder new default body hanlder
	 */
	public void setDefaultBodyHanlder(boolean defaultBodyHanlder) {
		this.defaultBodyHanlder = defaultBodyHanlder;
	}

	/** {@return the handler} */
	public HttpMessageBodyHandler getHandler() {
		return handler;
	}

	/**
	 * Sets the handler.
	 *
	 * @param handler callback invoked with the operation result
	 */
	public void handler(HttpMessageBodyHandler handler) {
		this.handler = handler;
	}

	/** {@return the body} */
	public Buffer getBody() {
		return body;
	}

	/**
	 * Sets the body.
	 *
	 * @param body new body
	 */
	public void setBody(Buffer body) {
		this.body = body;
	}

	/** {@return the form data} */
	public Map<String, Buffer> getFormData() {
		return formData;
	}

	/**
	 * Sets the form data.
	 *
	 * @param formData new form data
	 */
	public void setFormData(Map<String, Buffer> formData) {
		this.formData = formData;
	}

	/** {@return the file upload directory} */
	public Path getFileUploadDir() {
		return fileUploadDir;
	}

	/**
	 * Sets the file upload directory.
	 *
	 * @param fileUploadDir new file upload directory
	 */
	public void setFileUploadDir(Path fileUploadDir) {
		this.fileUploadDir = fileUploadDir;
	}

	/**
	 * Returns the header.
	 *
	 * @param string string for this operation
	 * @return the header
	 */
	public String getHeader(String string) {
		return headers().get(string);
	}

	/** {@return the connection} */
	public HttpConnection connection() {
		return connection;
	}

}
