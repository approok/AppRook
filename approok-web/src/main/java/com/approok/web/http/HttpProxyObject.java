package com.approok.web.http;

/** Holds the upstream response socket associated with a proxy connection. */
public class HttpProxyObject {

	private HttpMessageSocket<HttpServerResponse> socket;

	/**
	 * Creates a HTTP proxy object with the supplied socket.
	 *
	 * @param socket socket for this operation
	 */
	public HttpProxyObject(HttpMessageSocket<HttpServerResponse> socket) {
		this.setSocket(socket);
	}

	/** {@return the socket} */
	public HttpMessageSocket<HttpServerResponse> getSocket() {
		return socket;
	}

	/**
	 * Sets the socket.
	 *
	 * @param socket new socket
	 */
	public void setSocket(HttpMessageSocket<HttpServerResponse> socket) {
		this.socket = socket;
	}

}
