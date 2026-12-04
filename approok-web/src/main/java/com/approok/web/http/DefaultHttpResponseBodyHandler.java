package com.approok.web.http;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;

/** Adapts each received response-body chunk to a {@link Handler Handler&lt;Buffer&gt;}. */
public abstract class DefaultHttpResponseBodyHandler extends HttpResponseBodyHandler implements Handler<Buffer> {

	private Buffer buffer;
	
	/** Creates a HTTP response body handler for use by the hosting component. */
	public DefaultHttpResponseBodyHandler() {
		buffer=Buffer.buffer();
	}
	
	@Override
	public void handleRequestBody(Buffer buff) {
		buffer.appendBuffer(buff);
	}

	@Override
	public void handleEnd() {
		handle(buffer);		
	}
}
