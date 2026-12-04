package com.approok.web.config;

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonProperty;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.cors.CorsConfigBuilder;

/**
 * Configures whether the HTTP pipeline installs CORS handling and which origin, methods
 * and headers the handler permits. Enable it and set the intended origin before starting the server.
 */
public class CorsConfig implements Serializable {

	private static final long serialVersionUID = 5245367995763381528L;

	/** Creates a CORS policy with the default settings. */
	public CorsConfig() {
	}

	/**
	 * The default Allow Cross-Origin Pattern = {@code *}
	 */
	public static final String DEFAULT_ALLOW_CROSS_ORIGIN_PATTERN = "*";

	/**
	 * The default Allow Cross-Origin Resource Shearing = {@code false}
	 */
	public static final boolean DEFAULT_ALLOW_CROSS_ORIGIN = false;

	/** Origins. */
	@JsonProperty(value = "origins")
	private String origins = DEFAULT_ALLOW_CROSS_ORIGIN_PATTERN;
	/** Allow. */
	@JsonProperty(value = "allow")
	private boolean allow = DEFAULT_ALLOW_CROSS_ORIGIN;
	/** Allowed headers. */
	@JsonProperty(value = "allowedHeaders")
	private String[] allowedHeaders;
	/** Allowed methods. */
	@JsonProperty(value = "allowedMethods")
	private HttpMethod[] allowedMethods;

	/**
	 * Set the server allow cross-origin resource shearing
	 *
	 * @param allow whether allow is enabled
	 * @return this CORS configuration
	 */
	public CorsConfig allow(boolean allow) {
		this.allow = allow;
		return this;
	}

	/**
	 * Is the server allow cross-origin resource shearing
	 *
	 * @return whether allow is set
	 */
	public boolean isAllowCrossOrigin() {
		return allow;
	}

	/**
	 * Get the allowed origin. This can either be a wildcard or an origin value.
	 * <p>
	 * the value that will be used for the CORS response header
	 * 'Access-Control-Allow-Origin'
	 *
	 * @return the origins
	 */
	public String allowOrigins() {
		return origins;
	}

	/**
	 * Set the allowed origin. This can either be a wildcard or an origin value.
	 * <p>
	 * the value that will be used for the CORS response header
	 * 'Access-Control-Allow-Origin'
	 *
	 * @param allowCrossOrigins allow cross origins for this operation
	 * @return this CORS configuration
	 */
	public CorsConfig allowOrigins(String allowCrossOrigins) {
		this.origins = allowCrossOrigins;
		return this;
	}

	/**
	 * Get the allowed set of Request Headers.
	 *
	 * The header names returned from this method will be used to set the CORS
	 * 'Access-Control-Allow-Headers' response header.
	 *
	 * @return {@code Set<String>} of strings that represent the allowed Request
	 *         Headers.
	 */
	public String[] allowedHeaders() {
		return allowedHeaders;
	}

	/**
	 * Sets the request headers permitted by CORS configuration.
	 * @param headers permitted header names
	 */
	public void allowedHeaders(String[] headers) {
		this.allowedHeaders = headers;
	}

	/**
	 * Get the allowed HTTP Request Methods for CORS
	 *
	 * @return the allowed methods
	 */
	public HttpMethod[] allowedMethods() {
		return allowedMethods;
	}

	/**
	 * Sets the methods permitted by CORS configuration.
	 * @param allowedMethods permitted HTTP methods
	 */
	public void allowedMethods(HttpMethod[] allowedMethods) {
		this.allowedMethods = allowedMethods;
	}

	/**
	 * Builds a Netty configuration from the current origin, headers and methods. The generated
	 * policy allows credentials and null origins. An unspecified header list allows all headers.
	 *
	 * @return Netty policy for pipeline installation
	 */ 
	public io.netty.handler.codec.http.cors.CorsConfig toNettyCorsConfig() {
		CorsConfigBuilder builder = CorsConfigBuilder.forOrigin(origins).allowNullOrigin().allowCredentials();
		if (allowedHeaders != null) { 
			builder.allowedRequestHeaders(allowedHeaders);
		}else {
			builder.allowedRequestHeaders("*");
		}
		if (allowedMethods != null) {
			builder.allowedRequestMethods(allowedMethods);
		}
		return builder.build();

	}

}
