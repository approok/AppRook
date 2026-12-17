package com.approok.web.config;

import java.io.Serializable;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonSetter;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.cors.CorsConfigBuilder;
import io.netty.util.NetUtil;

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
	 * The historical wildcard value. Enabled policies require concrete origins.
	 */
	public static final String DEFAULT_ALLOW_CROSS_ORIGIN_PATTERN = "*";

	/**
	 * The default cross-origin resource sharing setting = {@code false}
	 */
	public static final boolean DEFAULT_ALLOW_CROSS_ORIGIN = false;

	/** Origins. */
	private String origins;
	private List<String> originList;
	/** Allow. */
	@JsonProperty(value = "allow")
	private boolean allow = DEFAULT_ALLOW_CROSS_ORIGIN;
	@JsonProperty("allowCredentials")
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private Boolean allowCredentials;
	@JsonProperty("allowAdditionalNullOrigin")
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private Boolean allowAdditionalNullOrigin;
	/** Allowed headers. */
	@JsonProperty(value = "allowedHeaders")
	private String[] allowedHeaders;
	/** Allowed methods. */
	@JsonProperty(value = "allowedMethods")
	private HttpMethod[] allowedMethods;

	/**
	 * Sets whether an explicit cross-origin policy may be enabled.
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
	 * Returns the configured value of the single-origin form.
	 *
	 * @return the single-origin value, or null when it is unset
	 */
	public String allowOrigins() {
		return origins;
	}

	/**
	 * Selects a single HTTP or HTTPS origin. An enabled policy rejects wildcards.
	 *
	 * @param allowCrossOrigins the origin, or null to clear the single-origin form
	 * @return this CORS configuration
	 */
	public CorsConfig allowOrigins(String allowCrossOrigins) {
		this.origins = allowCrossOrigins;
		return this;
	}

	/**
	 * Selects explicit HTTP or HTTPS origins. The policy takes a copy of the supplied list.
	 *
	 * @param origins the allowed origins, or null to clear the list form
	 * @return this CORS configuration
	 */
	public CorsConfig allowOriginList(List<String> origins) {
		this.originList = origins == null ? null : new ArrayList<>(origins);
		return this;
	}

	@JsonGetter("origins")
	private Object jsonOrigins() {
		checkOriginForm();
		return originList == null ? origins : originList;
	}

	@JsonSetter("origins")
	private void setJsonOrigins(Object value) {
		if (value == null || value instanceof String) {
			allowOrigins((String) value);
			allowOriginList(null);
			return;
		}
		if (!(value instanceof List<?> values)) {
			throw new IllegalArgumentException("CORS origins must be a string or an array of strings");
		}
		List<String> list = new ArrayList<>();
		for (Object entry : values) {
			if (!(entry instanceof String origin)) {
				throw new IllegalArgumentException("CORS origins must contain only strings");
			}
			list.add(origin);
		}
		allowOrigins(null);
		allowOriginList(list);
	}

	private void checkOriginForm() {
		if (origins != null && originList != null) {
			throw new IllegalArgumentException("CORS origins must use either the single-origin or list form");
		}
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
	 * Controls whether this policy advertises support for credentialed requests.
	 * Credentials are disabled unless explicitly enabled.
	 *
	 * @param allowCredentials whether to allow credentials
	 * @return this CORS configuration
	 */
	public CorsConfig allowCredentials(boolean allowCredentials) {
		this.allowCredentials = allowCredentials;
		return this;
	}

	/**
	 * Retains the legacy option for configuration compatibility. Enabled policies reject
	 * a request to allow an opaque origin.
	 *
	 * @param allowAdditionalNullOrigin the legacy null-origin flag
	 * @return this CORS configuration
	 */
	public CorsConfig allowAdditionalNullOrigin(boolean allowAdditionalNullOrigin) {
		this.allowAdditionalNullOrigin = allowAdditionalNullOrigin;
		return this;
	}

	/**
	 * Builds a Netty configuration using the configured origin, capabilities, headers and methods.
	 * An unspecified header list emits the wildcard header value.
	 *
	 * @return Netty policy for pipeline installation
	 */
	public io.netty.handler.codec.http.cors.CorsConfig toNettyCorsConfig() {
		if (!allow) {
			return CorsConfigBuilder.forOrigins().disable().build();
		}
		checkOriginForm();
		if (Boolean.TRUE.equals(allowAdditionalNullOrigin)) {
			throw new IllegalArgumentException("CORS cannot allow opaque origins");
		}

		Set<String> allowed = new LinkedHashSet<>();
		if (origins != null) {
			addOrigin(allowed, origins);
		} else if (originList != null) {
			originList.forEach(origin -> addOrigin(allowed, origin));
		}
		CorsConfigBuilder builder = CorsConfigBuilder.forOrigins(allowed.toArray(String[]::new));
		if (allowed.isEmpty()) {
			return builder.disable().build();
		}
		if (Boolean.TRUE.equals(allowCredentials)) {
			builder.allowCredentials();
		}
		builder.allowedRequestHeaders(allowedHeaders == null ? new String[] {"*"} : allowedHeaders);
		if (allowedMethods != null) {
			builder.allowedRequestMethods(allowedMethods);
		}
		return builder.build();
	}

	private static void addOrigin(Set<String> allowed, String value) {
		if (value == null) throw invalidOrigin();
		URI uri;
		try {
			uri = URI.create(value);
		} catch (IllegalArgumentException failure) {
			throw invalidOrigin();
		}
		String scheme = uri.getScheme();
		String host = uri.getHost();
		int port = uri.getPort();
		boolean https = "https".equalsIgnoreCase(scheme);
		if ((!https && !"http".equalsIgnoreCase(scheme)) || host == null || host.contains("%")
				|| uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
				|| !"".equals(uri.getRawPath()) || port == 0 || port > 65535
				|| (port == -1 && !host.equalsIgnoreCase(uri.getRawAuthority()))) {
			throw invalidOrigin();
		}

		String name = scheme.toLowerCase(Locale.ROOT) + "://" + browserHost(host);
		int defaultPort = https ? 443 : 80;
		allowed.add(value);
		if (port == -1 || port == defaultPort) {
			allowed.add(name);
			allowed.add(name + ":" + defaultPort);
		} else {
			allowed.add(name + ":" + port);
		}
	}

	private static String browserHost(String host) {
		if (!host.startsWith("[")) {
			return host.toLowerCase(Locale.ROOT);
		}
		byte[] address = NetUtil.createByteArrayFromIpAddressString(host);
		if (address == null || address.length != 16) {
			throw invalidOrigin();
		}
		return "[" + NetUtil.bytesToIpAddress(address) + "]";
	}

	private static IllegalArgumentException invalidOrigin() {
		return new IllegalArgumentException("CORS requires explicit HTTP or HTTPS origins with no path, query or fragment");
	}
}
