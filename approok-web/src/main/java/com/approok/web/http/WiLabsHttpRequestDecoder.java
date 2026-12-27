package com.approok.web.http;

import com.approok.web.config.HttpServerConfig;

/**
 * Compatibility name for {@link AppRookHttpRequestDecoder} throughout AppRook 1.x.
 */
public class WiLabsHttpRequestDecoder extends AppRookHttpRequestDecoder {

	/**
	 * Creates a decoder for one connection.
	 *
	 * @param config HTTP server parsing limits
	 */
	public WiLabsHttpRequestDecoder(HttpServerConfig config) {
		super(config);
	}
}
