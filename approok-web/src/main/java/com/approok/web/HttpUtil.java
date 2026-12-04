package com.approok.web;

import java.util.Base64;
import java.util.List;

import com.approok.core.buffer.Buffer;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.utils.Util;
import com.approok.web.http.HttpHeaderValues;
import com.approok.web.http.HttpHeaders;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpServerResponse;

import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;

/**
 * Writes status codes, headers and common payload shapes to an HTTP response, then
 * submits the response to its channel. Use the overload matching the response representation.
 */
public class HttpUtil {

	/** Creates a HTTP util with default field values. */
	public HttpUtil() {
	}

	/**
	 * End the request by the given status and responseBody.
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param contentType  Response MimeType
	 * @param responseBody response body for this operation
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status, String contentType, String responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
		response.setStatus(HttpResponseStatus.OK);
		response.write(Buffer.buffer(responseBody));
		response.end();

	}

	/**
	 * End the request by the given status and responseBody.
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param contentType  Response MimeType
	 * @param responseBody response body for this operation
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status, String contentType, byte[] responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
		response.setStatus(status);
		response.write(Buffer.buffer(responseBody));
		response.end();

	}

	/**
	 * Same as the {@link endResponse } method and content-type of response is set
	 * automatically
	 * <p>
	 * {@code Response content-type -> application/json }
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param responseBody response body for this operation
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status, String responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, HttpHeaderValues.TEXT_PLAIN);
		response.setStatus(status);
		response.write(Buffer.buffer(responseBody));
		response.end();
	}

	/**
	 * End the request by the given status and responseBody
	 * <p>
	 * The response body is sent as byte array with {@link Base64 } encoding
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param contentType  Response MimeType
	 * @param responseBody response body for this operation
	 */
	public static void endResponseBase64(HttpServerResponse response, HttpResponseStatus status, String contentType, Object responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
		response.setStatus(status);
		response.write(Buffer.buffer(Base64.getEncoder().encode(Util.objectToBuffer(responseBody))));
		response.end();
	}

	/**
	 * Same as the {@link endResponseBase64 } method and content-type of response is
	 * set automatically
	 * <p>
	 * {@code Response content-type -> application/octet-stream }
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param responseBody response body for this operation
	 */
	public static void endResponseBase64(HttpServerResponse response, HttpResponseStatus status, Object responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, HttpHeaderValues.APPLICATION_OCTET_STREAM);
		response.setStatus(status);
		response.getChannelContext().write(Buffer.buffer(Base64.getEncoder().encode(Util.objectToBuffer(responseBody))));
		response.end();
	}

	/**
	 * End the request by the given status and responseBody
	 * <p>
	 * The response body is sent as byte array
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param contentType  Response MimeType
	 * @param responseBody response body for this operation
	 */
	public static void endResponseByteArray(HttpServerResponse response, HttpResponseStatus status, String contentType, Object responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, contentType);
		response.setStatus(status);
		response.write(Buffer.buffer(Util.objectToBuffer(responseBody)));
		response.end();
	}

	/**
	 * Same as the {@link endResponseByteArray } method and content-type of response
	 * is set automatically
	 * <p>
	 * {@code Response content-type -> application/octet-stream }
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param responseBody response body for this operation
	 */
	public static void endResponseByteArray(HttpServerResponse response, HttpResponseStatus status, Object responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, HttpHeaderValues.APPLICATION_OCTET_STREAM);
		response.setStatus(status);
		response.write(Buffer.buffer(Util.objectToBuffer(responseBody)));
		response.end();
	}

	/**
	 * End the request by the given status and responseBody content-type of response
	 * is set automatically
	 * <p>
	 * {@code Response content-type -> application/json }
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param responseBody response body for this operation
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status, JsonObject responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, HttpHeaderValues.APPLICATION_JSON);
		response.setStatus(status);
		response.write(responseBody.toBuffer());
		response.end();
	}

	/**
	 * End the request by the given status and responseBody content-type of response
	 * is set automatically
	 * <p>
	 * {@code Response content-type -> application/json }
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param responseBody response body for this operation
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status, JsonArray responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, HttpHeaderValues.APPLICATION_JSON);
		response.setStatus(status);
		response.write(responseBody.toBuffer());
		response.end();
	}

	/**
	 * End the request by the given status and responseBody content-type of response
	 * is set automatically
	 * <p>
	 * {@code Response content-type -> application/json }
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param responseBody response body for this operation
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status, List<JsonObject> responseBody) {
		HttpUtil.endResponse(response, status, new JsonArray(responseBody));
	}

	/**
	 * Same as the {@link endResponse} method and content-type of response is set
	 * automatically
	 * <p>
	 * {@code Response content-type -> application/octet-stream }
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param responseBody response body for this operation
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status, byte[] responseBody) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, HttpHeaderValues.APPLICATION_OCTET_STREAM);
		response.setStatus(status);
		response.write(Buffer.buffer(responseBody));
		response.end();
	}

	/**
	 * End the request by the given status,contentType and current body
	 *
	 * @param response response for this operation
	 * @param status status for this operation
	 * @param contentType content type for this operation
	 */
	public static void endResponseWithContentType(HttpServerResponse response, HttpResponseStatus status, String contentType) {
		response.putHeader(HttpHeaders.CONTENT_TYPE, contentType.toString());
		response.setStatus(status);
		response.end();
	}

	/**
	 * Ends a response with the JSON content type and the supplied status.
	 * @param response response to finish
	 * @param status HTTP status
	 */
	public static void endResponseAppJson(HttpServerResponse response, HttpResponseStatus status) {
		HttpUtil.endResponseWithContentType(response, status, HttpHeaderValues.APPLICATION_JSON.toString());
	}

	/**
	 * Deny and end the request with HTTP Status Code : FORBIDDEN
	 *
	 * @param response response for this operation
	 */

	public static void denyAction(HttpServerResponse response) {
		response.setStatus(HttpResponseStatus.FORBIDDEN);
		response.write(Buffer.buffer("You are not authorized to perform this operation!"));
		response.endAndClose();
	}

	/**
	 * Ends a response with the specified status and no supplied body.
	 * @param response response to finish
	 * @param status HTTP status
	 */
	public static void endResponse(HttpServerResponse response, HttpResponseStatus status) {
		response.setStatus(status);
		response.end();
	}

	/**
	 * Deny and end the request with HTTP Status Code : FORBIDDEN and custom message
	 *
	 * @param response response for this operation
	 * @param message message text
	 */
	public static void denyAction(HttpServerResponse response, String message) {
		response.setStatus(HttpResponseStatus.FORBIDDEN);
		response.write(Buffer.buffer(message));
		response.endAndClose();
	}

	/**
	 * Deny the request with HTTP Status Code : FORBIDDEN
	 *
	 * @param response response for this operation
	 */
	public static void denyActionWithoutend(HttpServerResponse response) {
		response.setStatus(HttpResponseStatus.FORBIDDEN);
		response.write(Buffer.buffer("You are not authorized to perform this operation!"));

	}

	/**
	 * If the request not matched with the routes in the routers, close the request
	 *
	 * @param request request for this operation
	 */
	public static void throwResourceNotFound(HttpRequest request) {
		HttpServerResponse response = new HttpServerResponse(request.getSocket(), request.protocolVersion(), HttpResponseStatus.NOT_FOUND, false);
		response.setStatus(HttpResponseStatus.FORBIDDEN);
		response.write(Buffer.buffer("Resource not found -> " + request));
		response.endAndClose();

	}

	/**
	 * Create a HttpServerResponse and write the channel with the given status
	 *
	 * @param ctx context for this operation
	 * @param message message text
	 * @param status status for this operation
	 */
	public static void endWithErrorMessage(ChannelHandlerContext ctx, String message, HttpResponseStatus status) {
		HttpServerResponse httpServerResponse = new HttpServerResponse(ctx, HttpVersion.HTTP_1_1, status, false);
		httpServerResponse.write(Buffer.buffer(message));
		HttpUtil.endResponse(httpServerResponse, status);
	}


}
