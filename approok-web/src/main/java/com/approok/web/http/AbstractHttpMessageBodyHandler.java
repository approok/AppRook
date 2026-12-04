package com.approok.web.http;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;

import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.FileUpload;

/**
 * Adapts callback accessors to overridable methods for body bytes, multipart data and end events.
 * Optionally bind a message at construction for use by the callbacks.
 *
 * @param <T> HTTP message type being handled
 */
public abstract class AbstractHttpMessageBodyHandler<T extends HttpMessage>  implements HttpMessageBodyHandler {

	/** Message assigned at construction, or {@code null} for an unbound handler. */
	protected final T message;

	/**
	 * Creates the handler with its associated message.
	 *
	 * @param httpObject message available to the callbacks
	 */
	public AbstractHttpMessageBodyHandler(T httpObject) {
		this.message = httpObject;
	}

	/** Creates a handler without an associated message. */
	public AbstractHttpMessageBodyHandler() {
		message= null;
	}

	private Handler<Buffer> handler = new Handler<Buffer>() {
		@Override
		public void handle(Buffer buff) {
			handleRequestBody(buff);
		}
	};

	private Handler<Void> endHandler = new Handler<Void>() {
		@Override
		public void handle(Void event) {
			handleEnd();
		}
	};

	private Handler<Attribute> handlerFormAttr = new Handler<Attribute>() {
		@Override
		public void handle(Attribute data) {
			handleFormAttr(data);
		}
	};

	private Handler<FileUpload> handlerFileUpload = new Handler<FileUpload>() {
		@Override
		public void handle(FileUpload fileUpload) {
			handleFileUpload(fileUpload);
		}
	};

	@Override
	public Handler<Buffer> handler() {
		return handler;
	}

	/**
	 * Processes bytes delivered by the HTTP body callback.
	 *
	 * @param buff body chunk from the pipeline
	 */
	public abstract void handleRequestBody(Buffer buff);

	/**
	 * Processes a decoded multipart form attribute.
	 *
	 * @param data attribute supplied by the decoder
	 */
	public abstract void handleFormAttr(Attribute data) ;
	

	/**
	 * Processes a decoded multipart file part.
	 *
	 * @param fileUpload file part supplied by the decoder
	 */
	public abstract void handleFileUpload(FileUpload fileUpload) ;
	
	/** Processes the end of the current HTTP message body. */
	public abstract void handleEnd();

	@Override
	public Handler<Void> endHandler() {
		return endHandler;
	}

	@Override
	public Handler<Attribute> handlerFormAttr() {
		return handlerFormAttr;
	}

	@Override
	public Handler<FileUpload> handlerFileUpload() {
		return handlerFileUpload;
	}

	/**
	 * Returns the message bound to this handler.
	 *
	 * @return bound message, or {@code null} for an unbound handler
	 */
	public T getRequest() {
		return message;
	}

}
