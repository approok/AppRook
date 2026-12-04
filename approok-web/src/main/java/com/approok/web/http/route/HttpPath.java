package com.approok.web.http.route;

import java.nio.file.Path;

import io.netty.handler.codec.http.HttpMethod;

/**
 * Immutable path rule for routing or serving a static file. The rule matches enabled requests
 * by method and normalized path prefix.
 */
public final class HttpPath {

	private final Path staticFile;
	private final String path;

	private final HttpMethod method;

	/** {@return the method} */
	public HttpMethod getMethod() {
		return method;
	}

	private final String name;
	private final int order;
	private final boolean enabled;

	/**
	 * Creates a named route rule.
	 *
	 * @param path path prefix to match
	 * @param name route name
	 * @param method HTTP method, or {@code null} to accept any method
	 * @param order route ordering value
	 * @param enabled whether the rule participates in matching
	 */
	public HttpPath(String path, String name, HttpMethod method, int order, boolean enabled) {
		this.path = HttpRouteMatcher.path(path);
		this.name = name;
		this.order = order;
		this.enabled = enabled;
		this.method = method;
		this.staticFile = null;
	}

	/**
	 * Creates a GET-only rule for a static file.
	 *
	 * @param path request path prefix
	 * @param staticFile local file to serve
	 * @param order route ordering value
	 * @param enabled whether the rule participates in matching
	 */
	public HttpPath(String path, Path staticFile, int order, boolean enabled) {
		this.path = HttpRouteMatcher.path(path);
		this.name = null;
		this.order = order;
		this.enabled = enabled;
		this.method = HttpMethod.GET;
		this.staticFile = staticFile;
	}

	/**
	 * Tests whether an enabled path rule accepts a request. Unparseable request paths produce false.
	 *
	 * @param uri request target to normalize and compare
	 * @param method request HTTP method
	 * @return whether this rule matches
	 */
	public boolean checkMatch(String uri, HttpMethod method)  {
		try {
			return enabled && (this.method == null || this.method.equals(method))
					&& HttpRouteMatcher.within(HttpRouteMatcher.path(uri), path);
		} catch (Exception e) {
			return false;
		}
	}

	@Override
	public String toString() {
		return "[name=" + name + ", path=" + path + ", order=" + order + "]";
	}

	/** {@return the order} */
	public int getOrder() {
		return order;
	}

	/** {@return the static file} */
	public Path getStaticFile() {
		return staticFile;
	}

	/** {@return the path} */
	public String getPath() {
		return path;
	}

	/** {@return whether this HTTP path is enabled} */
	public boolean isEnabled() {
		return enabled;
	}

}
