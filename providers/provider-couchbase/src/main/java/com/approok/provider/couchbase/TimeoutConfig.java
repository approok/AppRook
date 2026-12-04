package com.approok.provider.couchbase;

import java.io.Serializable;
import java.time.Duration;

import com.couchbase.client.java.env.ClusterEnvironment;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;


/**
 * Serializable Couchbase timeout values represented as durations. Attach these
 * settings to the application's SDK configuration where applicable.
 * @author muharrem ugurelli
 */
public class TimeoutConfig implements Serializable {

	private static final long serialVersionUID = 8962190502087691742L;

	/** Default kv timeout. */
	public static final Duration DEFAULT_KV_TIMEOUT = Duration.ofMillis(2500);
	/** Default kv durable timeout. */
	public static final Duration DEFAULT_KV_DURABLE_TIMEOUT = Duration.ofSeconds(10);
	/** Default management timeout. */
	public static final Duration DEFAULT_MANAGEMENT_TIMEOUT = Duration.ofSeconds(75);
	/** Default query timeout. */
	public static final Duration DEFAULT_QUERY_TIMEOUT = Duration.ofSeconds(75);
	/** Default view timeout. */
	public static final Duration DEFAULT_VIEW_TIMEOUT = Duration.ofSeconds(75);
	/** Default search timeout. */
	public static final Duration DEFAULT_SEARCH_TIMEOUT = Duration.ofSeconds(75);
	/** Default analytics timeout. */
	public static final Duration DEFAULT_ANALYTICS_TIMEOUT = Duration.ofSeconds(75);
	/** Default connect timeout. */
	public static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(10);
	/** Default disconnect timeout. */
	public static final Duration DEFAULT_DISCONNECT_TIMEOUT = Duration.ofSeconds(10);

	/** Kv timeout. */
	private Duration kvTimeout;
	/** Kv durable timeout. */
	private Duration kvDurableTimeout;
	/** Management timeout. */
	private Duration managementTimeout;
	/** Query timeout. */
	private Duration queryTimeout;
	/** View timeout. */
	private Duration viewTimeout;
	/** Search timeout. */
	private Duration searchTimeout;
	/** Analytics timeout. */
	private Duration analyticsTimeout;
	/** Connection timeout in milliseconds. */
	private Duration connectTimeout;

	/** Creates the Couchbase operation timeout configuration with defaults. */
	public TimeoutConfig() {

	}

	/**
	 * Decodes serialized timeout settings from a buffer.
	 * @param buffer encoded timeout configuration
	 * @return the decoded timeout settings
	 */
	public static TimeoutConfig fromBuffer(Buffer buffer) {
		return Json.decodeValue(buffer, TimeoutConfig.class);
	}

	/**
	 * Encodes timeout settings to a caller-owned buffer.
	 * @param timeoutConfig settings to encode
	 * @return encoded buffer
	 */
	public static Buffer toBuffer(TimeoutConfig timeoutConfig) {
		return Buffer.buffer(Json.encode(timeoutConfig));
	}

	/** {@return the kv timeout} */
	public Duration getKvTimeout() {
		return kvTimeout;
	}

	/**
	 * Sets the kv timeout.
	 *
	 * @param kvTimeout new kv timeout
	 */
	public void setKvTimeout(Duration kvTimeout) {
		this.kvTimeout = kvTimeout;
	}

	/** {@return the kv durable timeout} */
	public Duration getKvDurableTimeout() {
		return kvDurableTimeout;
	}

	/**
	 * Sets the kv durable timeout.
	 *
	 * @param kvDurableTimeout new kv durable timeout
	 */
	public void setKvDurableTimeout(Duration kvDurableTimeout) {
		this.kvDurableTimeout = kvDurableTimeout;
	}

	/** {@return the management timeout} */
	public Duration getManagementTimeout() {
		return managementTimeout;
	}

	/**
	 * Sets the management timeout.
	 *
	 * @param managementTimeout new management timeout
	 */
	public void setManagementTimeout(Duration managementTimeout) {
		this.managementTimeout = managementTimeout;
	}

	/** {@return the query timeout} */
	public Duration getQueryTimeout() {
		return queryTimeout;
	}

	/**
	 * Sets the query timeout.
	 *
	 * @param queryTimeout new query timeout
	 */
	public void setQueryTimeout(Duration queryTimeout) {
		this.queryTimeout = queryTimeout;
	}

	/** {@return the view timeout} */
	public Duration getViewTimeout() {
		return viewTimeout;
	}

	/**
	 * Sets the view timeout.
	 *
	 * @param viewTimeout new view timeout
	 */
	public void setViewTimeout(Duration viewTimeout) {
		this.viewTimeout = viewTimeout;
	}

	/** {@return the search timeout} */
	public Duration getSearchTimeout() {
		return searchTimeout;
	}

	/**
	 * Sets the search timeout.
	 *
	 * @param searchTimeout new search timeout
	 */
	public void setSearchTimeout(Duration searchTimeout) {
		this.searchTimeout = searchTimeout;
	}

	/** {@return the analytics timeout} */
	public Duration getAnalyticsTimeout() {
		return analyticsTimeout;
	}

	/**
	 * Sets the analytics timeout.
	 *
	 * @param analyticsTimeout new analytics timeout
	 */
	public void setAnalyticsTimeout(Duration analyticsTimeout) {
		this.analyticsTimeout = analyticsTimeout;
	}

	/** {@return the connection timeout in milliseconds} */
	public Duration getConnectTimeout() {
		return connectTimeout;
	}

	/**
	 * Sets the connection timeout in milliseconds.
	 *
	 * @param connectTimeout connection timeout in milliseconds
	 */
	public void setConnectTimeout(Duration connectTimeout) {
		this.connectTimeout = connectTimeout;
	}

}
