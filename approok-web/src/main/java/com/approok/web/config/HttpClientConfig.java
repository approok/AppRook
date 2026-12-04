package com.approok.web.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.approok.core.async.Handler;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.tls.SSLNetworkConfig;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.web.http.client.HttpClientRequest;

import io.netty.handler.codec.http.HttpObjectDecoder;

/**
 * Mutable client settings for HTTP decoding, transport and upstream connection pooling.
 * Set timeouts in milliseconds. Pool admission limits count active, connecting and idle sockets.
 * Configure the settings before constructing the client or gateway pool.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class HttpClientConfig extends NetworkClientConfig {

	private static final long serialVersionUID = 2273729199498569755L;

	/** Maximum length of the HTTP start line in bytes. */
	private int maxInitialLineLength = HttpObjectDecoder.DEFAULT_MAX_INITIAL_LINE_LENGTH;
	/** Maximum header size in bytes. */
	private int maxHeaderSize = HttpObjectDecoder.DEFAULT_MAX_HEADER_SIZE;;
	/** Maximum decoded chunk size in bytes. */
	private int maxChunkSize = HttpObjectDecoder.DEFAULT_MAX_CHUNK_SIZE;

	/**
	 * Maximum number of idle (pooled) upstream sockets kept per target endpoint.
	 * <p>
	 * {@code -1} (default) means the value is computed automatically at runtime:
	 * {@code workerThreads * 4}.
	 * <p>
	 * Guideline:
	 * <ul>
	 *   <li>Typical: {@code workerThreads * 2..8} depending on upstream latency.</li>
	 *   <li>High-latency upstreams benefit from larger pools (threads block waiting
	 *       for responses, so more idle sockets are needed to serve the next request).</li>
	 *   <li>Low-latency upstreams can use smaller pools.</li>
	 *   <li>Too large: wastes file descriptors and upstream server connections.</li>
	 *   <li>Too small: increases new-connect overhead under burst traffic.</li>
	 * </ul>
	 */
	
	private int maxPoolSizePerEndpoint = -1;

	/**
	 * Maximum time in milliseconds that a socket may remain idle in the pool
	 * before it is proactively closed by the eviction scheduler.
	 *
	 * <p>This value MUST be less than the backend server's own {@code idleTimeout}
	 * so that the pool discards the socket before the backend closes it.
	 * If the backend closes first, the socket appears healthy in the pool
	 * ({@code isOpen()+isActive()}) but is already half-closed — the next
	 * acquire will get a stale socket, fail, and open a new TCP connection,
	 * burning an ephemeral port each time.</p>
	 *
	 * <p>Rule of thumb: set this to 60–75 % of the backend {@code idleTimeout}.
	 * Example: backend idleTimeout = 15 s → set this to 10 000 ms (10 s).</p>
	 *
	 * <p>Set to {@code 0} or negative to disable proactive eviction
	 * (not recommended under sustained load).</p>
	 */
	private long idleSocketTimeout = 10_000L; // 10 seconds default

	// Gateway limits. Connection limits include connecting, leased and idle sockets.
	/** Maximum connections per endpoint. */
	private int maxConnectionsPerEndpoint = 256;
	/** Maximum total connections. */
	private int maxTotalConnections = 1024;
	/** Maximum pending acquires per endpoint. */
	private int maxPendingAcquiresPerEndpoint = 1024;
	/** Maximum pending acquires. */
	private int maxPendingAcquires = 4096;
	/** Acquisition timeout in milliseconds. */
	private long acquireTimeout = 5_000L;
	/** Total gateway exchange deadline, including routing, upload and downstream writes; 0 disables it. */
	private long requestTimeout = 120_000L;
	/** Maximum gap between response chunks while reading upstream; 0 disables it. */
	private long responseBodyTimeout = 30_000L;
	/** Consecutive transport failures before an endpoint is excluded from new requests. */
	private int endpointFailureThreshold = 3;
	/** Milliseconds before one request may probe an excluded endpoint. */
	private long endpointRecoveryDelay = 5_000L;

	/** Creates client settings with default HTTP decoding and gateway limits. */
	public HttpClientConfig() {
	}
	
	/**
	 * Copies transport and TLS settings. HTTP limits are also copied when the source is an
	 * {@code HttpClientConfig}.
	 *
	 * @param other source configuration
	 */
	public HttpClientConfig(SSLNetworkConfig other) {
		super(other);
		if (other instanceof HttpClientConfig http) {
			maxInitialLineLength = http.maxInitialLineLength;
			maxHeaderSize = http.maxHeaderSize;
			maxChunkSize = http.maxChunkSize;
			maxPoolSizePerEndpoint = http.maxPoolSizePerEndpoint;
			idleSocketTimeout = http.idleSocketTimeout;
			maxConnectionsPerEndpoint = http.maxConnectionsPerEndpoint;
			maxTotalConnections = http.maxTotalConnections;
			maxPendingAcquiresPerEndpoint = http.maxPendingAcquiresPerEndpoint;
			maxPendingAcquires = http.maxPendingAcquires;
			acquireTimeout = http.acquireTimeout;
			requestTimeout = http.requestTimeout;
			responseBodyTimeout = http.responseBodyTimeout;
			endpointFailureThreshold = http.endpointFailureThreshold;
			endpointRecoveryDelay = http.endpointRecoveryDelay;
		}
	}

	/**
	 * Returns the maximum connecting, leased and idle sockets for one upstream endpoint.
	 *
	 * @return configured count
	 */
	public int getMaxConnectionsPerEndpoint() { return maxConnectionsPerEndpoint; }
	/**
	 * Returns the consecutive transport failures required to exclude an endpoint.
	 *
	 * @return configured count
	 */
	public int getEndpointFailureThreshold() { return endpointFailureThreshold; }
	/**
	 * Sets the consecutive transport failures required to exclude an endpoint.
	 *
	 * @param value positive failure count
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is nonpositive
	 */
	public HttpClientConfig setEndpointFailureThreshold(int value) {
		if (value < 1) throw new IllegalArgumentException("endpointFailureThreshold must be positive");
		endpointFailureThreshold = value; return this;
	}
	/**
	 * Returns the delay in milliseconds before a request can probe an excluded endpoint.
	 *
	 * @return configured duration in milliseconds
	 */
	public long getEndpointRecoveryDelay() { return endpointRecoveryDelay; }
	/**
	 * Sets the delay in milliseconds before a request can probe an excluded endpoint.
	 *
	 * @param value positive delay in milliseconds
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is nonpositive
	 */
	public HttpClientConfig setEndpointRecoveryDelay(long value) {
		if (value < 1) throw new IllegalArgumentException("endpointRecoveryDelay must be positive");
		endpointRecoveryDelay = value; return this;
	}
	/**
	 * Sets the maximum connecting, leased and idle sockets for one upstream endpoint.
	 *
	 * @param value positive connection count
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is nonpositive
	 */
	public HttpClientConfig setMaxConnectionsPerEndpoint(int value) {
		if (value < 1) throw new IllegalArgumentException("maxConnectionsPerEndpoint must be positive");
		maxConnectionsPerEndpoint = value; return this;
	}
	/**
	 * Returns the maximum connecting, leased and idle sockets across the gateway pool.
	 *
	 * @return configured count
	 */
	public int getMaxTotalConnections() { return maxTotalConnections; }
	/**
	 * Sets the maximum connecting, leased and idle sockets across the gateway pool.
	 *
	 * @param value positive connection count
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is nonpositive
	 */
	public HttpClientConfig setMaxTotalConnections(int value) {
		if (value < 1) throw new IllegalArgumentException("maxTotalConnections must be positive");
		maxTotalConnections = value; return this;
	}
	/**
	 * Returns the limit on acquisition requests waiting for one endpoint.
	 *
	 * @return configured count
	 */
	public int getMaxPendingAcquiresPerEndpoint() { return maxPendingAcquiresPerEndpoint; }
	/**
	 * Sets the limit on acquisition requests waiting for one endpoint.
	 *
	 * @param value positive request count
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is nonpositive
	 */
	public HttpClientConfig setMaxPendingAcquiresPerEndpoint(int value) {
		if (value < 1) throw new IllegalArgumentException("maxPendingAcquiresPerEndpoint must be positive");
		maxPendingAcquiresPerEndpoint = value; return this;
	}
	/**
	 * Returns the limit on acquisition requests waiting across all endpoints.
	 *
	 * @return configured count
	 */
	public int getMaxPendingAcquires() { return maxPendingAcquires; }
	/**
	 * Sets the limit on acquisition requests waiting across all endpoints.
	 *
	 * @param value positive request count
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is nonpositive
	 */
	public HttpClientConfig setMaxPendingAcquires(int value) {
		if (value < 1) throw new IllegalArgumentException("maxPendingAcquires must be positive");
		maxPendingAcquires = value; return this;
	}
	/**
	 * Returns the pool acquisition deadline in milliseconds.
	 *
	 * @return configured duration in milliseconds
	 */
	public long getAcquireTimeout() { return acquireTimeout; }
	/**
	 * Sets the pool acquisition deadline in milliseconds.
	 *
	 * @param value positive timeout in milliseconds
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is nonpositive
	 */
	public HttpClientConfig setAcquireTimeout(long value) {
		if (value < 1) throw new IllegalArgumentException("acquireTimeout must be positive");
		acquireTimeout = value; return this;
	}
	/**
	 * Returns the entire gateway exchange deadline in milliseconds, with zero disabling the deadline.
	 *
	 * @return configured duration in milliseconds
	 */
	public long getRequestTimeout() { return requestTimeout; }
	/**
	 * Sets the entire gateway exchange deadline in milliseconds, with zero disabling the deadline.
	 *
	 * @param value nonnegative timeout in milliseconds
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is negative
	 */
	public HttpClientConfig setRequestTimeout(long value) {
		if (value < 0) throw new IllegalArgumentException("requestTimeout must not be negative");
		requestTimeout = value; return this;
	}
	/**
	 * Returns the maximum gap in milliseconds between upstream body chunks, with zero disabling the timer.
	 *
	 * @return configured duration in milliseconds
	 */
	public long getResponseBodyTimeout() { return responseBodyTimeout; }
	/**
	 * Sets the maximum gap in milliseconds between upstream body chunks, with zero disabling the timer.
	 *
	 * @param value nonnegative timeout in milliseconds
	 * @return this configuration
	 * @throws IllegalArgumentException if the value is negative
	 */
	public HttpClientConfig setResponseBodyTimeout(long value) {
		if (value < 0) throw new IllegalArgumentException("responseBodyTimeout must not be negative");
		responseBodyTimeout = value; return this;
	}
	
	/**
	 * Gets maximum length of the initial line
	 *
	 * @return the maximum length of the HTTP start line in bytes
	 */
	public int getMaxInitialLineLength() {
		return maxInitialLineLength;
	}

	/**
	 * Sets the maximum accepted HTTP start-line length.
	 * @param maxInitialLineLength maximum length in bytes
	 * @return this client configuration
	 */
	public HttpClientConfig setMaxInitialLineLength(int maxInitialLineLength) {
		this.maxInitialLineLength = maxInitialLineLength;
		return this;
	}

	/**
	 * Gets the maximum length of all headers
	 * 
	 * @return Returns the maximum length of all headers
	 */
	public int getMaxHeaderSize() {
		return maxHeaderSize;
	}

	/**
	 * Set the maximum length of all headers
	 *
	 * @param maxHeaderSize the new maximum length
	 * @return for fluently coding
	 */
	public HttpClientConfig setMaxHeaderSize(int maxHeaderSize) {
		this.maxHeaderSize = maxHeaderSize;
		return this;
	}

	/**
	 * Gets the maximum HTTP chunk size
	 *
	 * @return the maximum decoded chunk size in bytes
	 */
	public int getMaxChunkSize() {
		return maxChunkSize;
	}

	/**
	 * Sets the largest chunks delivered by the HTTP decoder.
	 * @param maxChunkSize chunk size in bytes
	 * @return this client configuration
	 */
	public HttpClientConfig setMaxChunkSize(int maxChunkSize) {
		this.maxChunkSize = maxChunkSize;
		return this;
	};

	/**
	 * Gets the configured maximum idle pool size per upstream endpoint.
	 * <p>
	 * Returns {@code -1} when automatic sizing is in effect.
	 *
	 * @return configured value, or {@code -1} for auto
	 */
	public int getMaxPoolSizePerEndpoint() {
		return maxPoolSizePerEndpoint;
	}

	/**
	 * Sets the maximum number of idle (pooled) upstream sockets kept per target endpoint.
	 * <p>
	 * Use {@code -1} to let the pool calculate an appropriate size automatically
	 * based on the number of worker threads ({@code workerThreads * 4}).
	 *
	 * @param maxPoolSizePerEndpoint the pool cap, or {@code -1} for auto
	 * @return for fluently coding
	 */
	public HttpClientConfig setMaxPoolSizePerEndpoint(int maxPoolSizePerEndpoint) {
		this.maxPoolSizePerEndpoint = maxPoolSizePerEndpoint;
		return this;
	}

	/**
	 * Resolves the effective maximum pool size per endpoint using the given
	 * server worker thread count as the sizing hint.
	 * <p>
	 * If {@link #maxPoolSizePerEndpoint} is {@code -1} (auto), returns
	 * {@code max(4, serverWorkerThreads * 4)}.  Otherwise returns the configured
	 * value clamped to at least {@code 1}.
	 *
	 * <h4>Why {@code serverWorkerThreads * 4}?</h4>
	 * Each worker thread handles one in-flight upstream exchange at a time.
	 * Keeping 4× idle sockets per thread absorbs short bursts (e.g. login storms)
	 * without triggering new TCP connects, while staying well within OS fd limits.
	 * For high-latency upstreams (&gt;50 ms) consider raising the multiplier via
	 * {@link #setMaxPoolSizePerEndpoint(int)}.
	 *
	 * @param serverWorkerThreads actual thread count of the server's worker
	 *                            {@link io.netty.channel.EventLoopGroup}
	 * @return effective pool cap, always &ge; 1
	 */
	public int resolveMaxPoolSizePerEndpoint(int serverWorkerThreads) {
		if (maxPoolSizePerEndpoint < 0) {
			int threads = serverWorkerThreads > 0 ? serverWorkerThreads : getEventLoopGroupThreads();
			return Math.max(4, threads * 4);
		}
		return Math.max(1, maxPoolSizePerEndpoint);
	}

	/**
	 * Resolves the effective maximum pool size per endpoint.
	 * <p>
	 * Uses {@link #getEventLoopGroupThreads()} as the thread-count hint.
	 * Prefer {@link #resolveMaxPoolSizePerEndpoint(int)} when the real server
	 * worker-thread count is available.
	 *
	 * @return effective pool cap, always &ge; 1
	 */
	public int resolveMaxPoolSizePerEndpoint() {
		return resolveMaxPoolSizePerEndpoint(getEventLoopGroupThreads());
	}

	/**
	 * Gets the idle socket timeout in milliseconds.
	 *
	 * @return idle socket timeout, or {@code 0} if proactive eviction is disabled
	 */
	public long getIdleSocketTimeout() {
		return idleSocketTimeout;
	}

	/**
	 * Sets the maximum time a socket may stay idle in the pool before being
	 * proactively evicted. Must be less than the backend {@code idleTimeout}.
	 *
	 * @param idleSocketTimeout timeout in milliseconds; {@code 0} disables eviction
	 * @return for fluent chaining
	 */
	public HttpClientConfig setIdleSocketTimeout(long idleSocketTimeout) {
		this.idleSocketTimeout = idleSocketTimeout;
		return this;
	}

	/**
	 * Create a {@link HttpClientConfig} from given {@link JsonObject}
	 *
	 * @param config JSON object containing the configuration
	 * @return the resulting HTTP client configuration
	 */
	public static HttpClientConfig of(JsonObject config) {
		HttpClientConfig httpClientConfig = Json.decodeValue(config.encode(), HttpClientConfig.class);
		return httpClientConfig;
	}

}
