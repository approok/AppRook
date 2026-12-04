package com.approok.web.http;

import com.approok.web.config.HttpServerConfig;

import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequestDecoder;
import io.netty.handler.codec.http.HttpVersion;

/**
 * Netty request decoder configured from AppRook server parsing limits. It produces AppRook requests for the downstream HTTP handler.
 */
public class WiLabsHttpRequestDecoder extends HttpRequestDecoder {

	private java.util.Queue<HttpMethod> responseMethods;

	java.util.Queue<HttpMethod> trackResponseMethods() {
		if (responseMethods == null) responseMethods = new java.util.ArrayDeque<>();
		return responseMethods;
	}

	/**
	 * Creates a labs HTTP request decoder with the supplied configuration.
	 *
	 * @param config settings to use
	 */
	public WiLabsHttpRequestDecoder(HttpServerConfig config) {
		super(config.getMaxInitialLineLength(), config.getMaxHeaderSize(), config.getMaxChunkSize(), true,
				config.getDecoderInitialBufferSize());
	}

	@Override
	protected HttpMessage createMessage(String[] initialLine) throws Exception {
		
		if (!initialLine[2].startsWith("HT")) {
			throw new Exception("Invalid HttpVersion");
	
		}
		HttpRequest request = new HttpRequest(HttpVersion.valueOf(initialLine[2]), HttpMethod.valueOf(initialLine[0]), initialLine[1],
				validateHeaders);
		if (responseMethods != null) responseMethods.add(request.method());
		return request;
	}

}
