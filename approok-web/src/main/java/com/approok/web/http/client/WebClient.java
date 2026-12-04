package com.approok.web.http.client;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonObject;
import com.approok.web.http.HttpHeaderValues;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.util.AsciiString;

/** Builds outgoing HTTP requests against an explicitly selected host and port. */
public interface WebClient {

	
	/**
	 * Create a HTTP request to send to the server at the specified host and port.
	 * 
	 * @param method the HTTP method
	 * @param port   the port
	 * @param host   the host
	 * @param uri    the relative URI
	 * @return {@link HttpClientRequest}
	 */
	HttpClientRequest request(HttpMethod method, int port, String host, String uri);

	/**
	 * Create a HTTP GET request to send to the server at the specified host and
	 * port.
	 * 
	 * @param port the port
	 * @param host the host
	 * @param uri  the relative URI
	 * @return {@link HttpClientRequest}
	 */
	HttpClientRequest get(int port, String host, String uri);

	/**
	 * Create a HTTP POST request with given body as {@link Buffer} and content type
	 * to send to the server at the specified host and port.
	 * 
	 * @param port        the port
	 * @param host        the host
	 * @param uri         the relative URI
	 * @param requestBody the request body to be send
	 * @param contentType {@link HttpHeaderValues}
	 * @return {@link HttpClientRequest}
	 */
	HttpClientRequest post(int port, String host, String uri, Buffer requestBody, AsciiString contentType);

	/**
	 * Builds an HTTP POST request.
	 * @param port destination TCP port
	 * @param host destination host
	 * @param uri relative request URI
	 * @return request to configure and submit
	 */
	HttpClientRequest post(int port, String host, String uri);

	/**
	 * Create a HTTP POST request with given body as {@link Buffer} to send to the
	 * server at the specified host and port.
	 * 
	 * @param port        the port
	 * @param host        the host
	 * @param uri         the relative URI
	 * @param requestBody the request body to be send
	 * @return {@link HttpClientRequest}
	 */
	HttpClientRequest post(int port, String host, String uri, Buffer requestBody);

	/**
	 * Create a HTTP POST request with given body as {@link String} to send to the
	 * server at the specified host and port.
	 * 
	 * @param port        the port
	 * @param host        the host
	 * @param uri         the relative URI
	 * @param requestBody the request body to be send
	 * @return {@link HttpClientRequest}
	 */
	HttpClientRequest post(int port, String host, String uri, String requestBody);

	/**
	 * Create a HTTP POST request with given body as {@link JsonObject} to send to
	 * the server at the specified host and port.
	 * 
	 * @param port        the port
	 * @param host        the host
	 * @param uri         the relative URI
	 * @param requestBody the request body to be send
	 * @return {@link HttpClientRequest}
	 */
	HttpClientRequest post(int port, String host, String uri, JsonObject requestBody);
}
