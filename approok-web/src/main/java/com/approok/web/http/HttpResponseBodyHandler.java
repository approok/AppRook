package com.approok.web.http;

import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.multipart.Attribute;
import io.netty.handler.codec.http.multipart.FileUpload;

/**
 * Base for response body handlers that ignore incoming form attributes and upload parts.
 * Subclasses process response bytes and end-of-body events.
 */
public abstract class HttpResponseBodyHandler extends AbstractHttpMessageBodyHandler<HttpMessage> {

	/** Creates a HTTP response body handler for use by the hosting component. */
	public HttpResponseBodyHandler() {
		super(null);
	}

	/**
	 * Creates a HTTP response body handler with the supplied HTTP object.
	 *
	 * @param httpObject HTTP object for this operation
	 */
	public HttpResponseBodyHandler(HttpMessage httpObject) {
		super(httpObject);
	}

	@Override
	public void handleFileUpload(FileUpload fileUpload) {

	}

	@Override
	public void handleFormAttr(Attribute data) {

	}

}
