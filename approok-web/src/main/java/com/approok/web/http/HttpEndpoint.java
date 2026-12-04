package com.approok.web.http;

import io.netty.handler.codec.http.HttpScheme;

/**
 * The Http Endpoint class
 * 
 * @author muharrem ugurelli
 *
 */
public class HttpEndpoint {

	private final HttpScheme httpScheme;
	private final String host;
	private final int port;
	private final String targetNodeId;

	/**
	 * Creates a HTTP endpoint with the supplied HTTP scheme, host and port.
	 *
	 * @param httpScheme HTTP scheme for this operation
	 * @param host host for this operation
	 * @param port port for this operation
	 */
	public HttpEndpoint(HttpScheme httpScheme, String host, int port) {
		this(httpScheme, host, port, null);
	}

	private HttpEndpoint(HttpScheme httpScheme, String host, int port, String targetNodeId) {
		this.httpScheme = httpScheme;
		this.host = host;
		this.port = port;
		this.targetNodeId = targetNodeId;
	}

	/**
	 * Associates this route selection with the known upstream node, preserving endpoint identity.
	 *
	 * @param nodeId the node identifier
	 * @return the endpoint with the given node identifier
	 */
	public HttpEndpoint forNode(String nodeId) {
		return new HttpEndpoint(httpScheme, host, port, nodeId);
	}

	String targetNodeId() {
		return targetNodeId;
	}

	/** {@return the HTTP scheme} */
	public HttpScheme getHttpScheme() {
		return httpScheme;
	}

	/** {@return the host} */
	public String getHost() {
		return host;
	}

	/** {@return the port} */
	public int getPort() {
		return port;
	}

	/** Returns the canonical URL origin, e.g. {@code https://127.0.0.1:43344}. */
	@Override
	public String toString() {
		return httpScheme + "://" + host + ":" + port;
	}

	@Override
	public boolean equals(Object o) {
		if (this == o) return true;
		if (!(o instanceof HttpEndpoint)) return false;
		HttpEndpoint that = (HttpEndpoint) o;
		return port == that.port
				&& java.util.Objects.equals(host, that.host)
				&& java.util.Objects.equals(httpScheme, that.httpScheme);
	}

	@Override
	public int hashCode() {
		return java.util.Objects.hash(httpScheme, host, port);
	}
}
