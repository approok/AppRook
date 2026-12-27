package com.approok.web;

import java.lang.annotation.Annotation;
import java.text.SimpleDateFormat;
import java.time.format.DateTimeFormatter;

import com.approok.core.app.WiApplication;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.LogLevel;
import com.approok.core.utils.Util;
import com.approok.core.utils.AppRookUUID;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.http.HttpRoutingContext;
import com.approok.web.http.HttpServerResponse;

import io.netty.handler.codec.http.HttpResponseStatus;

/**
 * Connects route handlers to an HTTP application and supplies response and logging helpers. Extend
 * it and declare handler methods for your service, then register the controller with the
 * application.
 *
 * @author Muharrem Ugurelli
 */
public abstract class AbstractController implements HttpController {

	private final static String DEFAULT_DATE_FORMAT = "yyyy-MM-dd HH:mm:ss";

	private final static String HTTP_RESPONSE_ERROR_MESSAGE = "An error occurred when the method running.";

	private SimpleDateFormat mSimpleDateFormat;
	private DateTimeFormatter mDateTimeFormatter;
	private String errorMessage = HTTP_RESPONSE_ERROR_MESSAGE;
	private WiApplication arApplication;

	/** Creates a controller before its application is assigned. */
	protected AbstractController() {
		initController();
	}

	/**
	 * Sends the controller version through the current response.
	 *
	 * @param routingContext routing context for the version request
	 */
	@ServiceMethod(method = HttpMethod.GET, path = "version")
	public void getVersion(HttpRoutingContext routingContext) {

		Annotation annotationVersion = Util.getAnnotation(this.getClass(), Service.class);
		String version = "";
		if (annotationVersion != null) {
			version = ((Service) annotationVersion).version();
		}

		HttpServerResponse response = routingContext.response();
		try {
			HttpUtil.endResponse(response, HttpResponseStatus.OK, version);

		} catch (Exception e) {
			HttpUtil.endResponse(response, HttpResponseStatus.INTERNAL_SERVER_ERROR, e.getMessage());
			e.printStackTrace();

		}

	}

	private void initController() {
		setSimpleDateFormat(new SimpleDateFormat(DEFAULT_DATE_FORMAT));
		setDateTimeFormatter(DateTimeFormatter.ofPattern(DEFAULT_DATE_FORMAT));

	}

	/**
	 * Get the file list if the requests body contains form-data file
	 *
	 * @param routingContext routing context for this operation
	 * @return File Uploads in {@link JsonArray}
	 */
	public JsonArray getFiles(HttpRoutingContext routingContext) {

		JsonArray result = new JsonArray();
		if (routingContext.request().headers().contains("files")) {
			result = new JsonArray(routingContext.request().headers().get("files"));
		}

		return result;
	}

	/**
	 * Get the HttpRoutingContext Authentication data
	 * <p>
	 * If request not contains a token or authorities annotation of current method
	 * is null or "*",
	 * <p>
	 * return null
	 *
	 * @param routingContext routing context for this operation
	 * @return Authentication data {@link JsonObject}
	 */
	public JsonObject auth(HttpRoutingContext routingContext) {
		return routingContext.data().get("auth") != null ? new JsonObject(routingContext.data().get("auth").toString())
				: null;
	}

	/**
	 * End the response with the given status and cause
	 *
	 * @param response response for this operation
	 * @param cause underlying failure
	 * @param status    {@link HttpResponseStatus}
	 * @param logLevel  {@link LogLevel}
	 * @param createLog if true create a log with the given log level
	 */
	public void endWithError(HttpServerResponse response, Throwable cause, HttpResponseStatus status, LogLevel logLevel,
			boolean createLog) {

		if (createLog) {
			String trackingId = String.valueOf(AppRookUUID.timeBasedUUID().clockSequence());
			application().logger().trace(trackingId, cause, logLevel);
			HttpUtil.endResponse(response, status, getErrorMessage() + " Support Code = " + trackingId);
		} else {
			HttpUtil.endResponse(response, status, getErrorMessage());
		}

	}

	/**
	 * Same as
	 * the @{@link #endWithError(HttpServerResponse, Throwable, HttpResponseStatus, LogLevel, boolean)}
	 * but create a log with the given {@link LogLevel}
	 *
	 * @param response response for this operation
	 * @param cause underlying failure
	 * @param status status for this operation
	 * @param logLevel log level for this operation
	 */
	public void endWithErrorAndLog(HttpServerResponse response, Throwable cause, HttpResponseStatus status,
			LogLevel logLevel) {
		endWithError(response, cause, status, logLevel, true);
	}

	/**
	 * Ends the response and logs the error at error severity.
	 * @param response response to complete
	 * @param cause cause to report
	 * @param status HTTP status to send
	 */
	public void endWithErrorAndLog(HttpServerResponse response, Throwable cause, HttpResponseStatus status) {
		endWithError(response, cause, status, LogLevel.ERROR, true);
	}

	/**
	 * Ends the response with the specified error status.
	 * @param response response to complete
	 * @param cause cause to report
	 * @param status HTTP status to send
	 */
	public void endWithError(HttpServerResponse response, Throwable cause, HttpResponseStatus status) {
		endWithError(response, cause, status, LogLevel.TRACE, false);
	}

	/** {@return the simple date format} */
	public SimpleDateFormat getSimpleDateFormat() {
		return mSimpleDateFormat;
	}

	/**
	 * Sets the simple date format.
	 *
	 * @param mSimpleDateFormat new simple date format
	 */
	public void setSimpleDateFormat(SimpleDateFormat mSimpleDateFormat) {
		this.mSimpleDateFormat = mSimpleDateFormat;
	}

	/** {@return the date time formatter} */
	public DateTimeFormatter getDateTimeFormatter() {
		return mDateTimeFormatter;
	}

	/**
	 * Sets the date time formatter.
	 *
	 * @param mDateTimeFormatter new date time formatter
	 */
	public void setDateTimeFormatter(DateTimeFormatter mDateTimeFormatter) {
		this.mDateTimeFormatter = mDateTimeFormatter;
	}

	@Override
	public void deployed() {

	}

	@Override
	public void dispose() {

	}

	/** {@return the application} */
	public RestAPIApplication application() {
		return (RestAPIApplication) arApplication;
	}

	/**
	 * Sets the application that owns this controller.
	 *
	 * @param arApplication application that owns this controller
	 * @return this controller
	 */
	public AbstractController setWiApplication(WiApplication arApplication) {
		this.arApplication = arApplication;
		return this;
	}

	/** {@return the error message} */
	public String getErrorMessage() {
		return errorMessage;
	}

	/**
	 * Sets the error message.
	 *
	 * @param errorMessage new error message
	 */
	public void setErrorMessage(String errorMessage) {
		this.errorMessage = errorMessage;
	}

}
