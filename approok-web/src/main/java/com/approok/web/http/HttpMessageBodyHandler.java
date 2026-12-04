package com.approok.web.http;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;

import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.FileUpload;

/**
 * Receives callbacks as the HTTP pipeline reads a body. Implement it to process raw bytes, form
 * fields, file parts, or the end event. {@link AbstractHttpMessageBodyHandler} provides
 * overridable methods for these callbacks.
 */
public interface HttpMessageBodyHandler{

	/**
	 * Returns the callback for body bytes.
	 *
	 * @return body chunk callback
	 */
	public Handler<Buffer> handler();

	/**
	 * Returns the callback for decoded multipart form attributes.
	 *
	 * @return form attribute callback
	 */
	public Handler<Attribute> handlerFormAttr();

	/**
	 * Returns the callback for decoded multipart file data.
	 *
	 * @return file part callback
	 */
	public Handler<FileUpload> handlerFileUpload();

	/**
	 * Returns the callback signalled after the last body event.
	 *
	 * @return end-of-input callback
	 */
	public Handler<Void> endHandler();

}
