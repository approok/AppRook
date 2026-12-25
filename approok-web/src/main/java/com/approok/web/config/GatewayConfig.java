package com.approok.web.config;

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;

/**
 * Configuration for {@link com.approok.web.app.GatewayApplication}.
 *
 * <h2>Route catalog synchronization</h2>
 * Cluster discovery owns membership. Each REST router owns its versioned route catalog.
 * Gateways subscribe on startup, node join and TCP reconnection; route/readiness changes
 * are pushed over dedicated cluster messages and acknowledged. There is no catalog polling
 * or catalog lease. A healthy unchanged cluster produces no catalog traffic.
 * Missing or disconnected catalogs fail closed. HTTP endpoint failure history survives
 * control-plane reconnects and is removed only when its last member leaves or changes endpoint.
 * Each sender permits at most 16 in-flight catalog requests with a 2-second ACK timeout.
 * Only unacknowledged work is retried (200 ms exponential backoff, capped at 30 seconds,
 * plus up to 25 percent jitter). Bursts retain the latest snapshot per peer.
 * Updates are eventually consistent: a gateway may briefly use its previous catalog until
 * delivery succeeds. Deploy the matching core/web versions on REST nodes before gateways;
 * older peers without this protocol remain unavailable and are retried with backoff.
 * The existing full cluster TCP mesh and full catalog fan-out per change are unchanged.
 *
 * <h2>Request buffering</h2>
 * The proxy buffers each complete request before forwarding it. Set
 * {@code maxRequestBodyBytes} to the maximum HTTP body size in bytes, including
 * multipart fields and boundaries. It defaults to 8 MiB. Allow memory for
 * concurrent uploads when increasing this limit.
 *
 * <h2>Upstream connection pool</h2>
 * The gateway keeps a pool of idle HTTP/S sockets per upstream endpoint
 * ({@code scheme://host:port}).  Key tuning knobs live in
 * {@link HttpClientConfig}:
 * <ul>
 *   <li><b>maxPoolSizePerEndpoint</b> — maximum idle sockets per endpoint.
 *       {@code -1} (default) auto-sizes to {@code max(4, workerThreads × 4)}.
 *       Raise this for high-latency upstreams or sustained burst workloads;
 *       lower it when upstream server connection limits are tight.</li>
 *   <li><b>eventLoopGroupThreads</b> — worker thread count shared between the
 *       inbound server and the proxy client.  Affects the auto pool-size
 *       formula above.</li>
 *   <li><b>responseTimeout</b> — millis before a gateway-timeout (504) is
 *       returned to the caller.  Default: 60 000 ms.</li>
 *   <li><b>connectTimeout</b> — millis for the upstream TCP handshake.
 *       Default: 2 000 ms.</li>
 *   <li><b>endpointFailureThreshold</b> — consecutive transport failures before
 *       excluding an HTTP/S endpoint from node selection. Default: 3.</li>
 *   <li><b>endpointRecoveryDelay</b> — millis before one incoming request may
 *       probe an excluded endpoint. Default: 5 000 ms.</li>
 * </ul>
 * Health is shared by endpoint within this gateway, independently of cluster
 * socket health. Only method/path-compatible nodes remain eligible. A completed
 * HTTP response (including an application 5xx) resets the failure count. Client
 * cancellation, local queue saturation/wait deadlines and the total exchange
 * deadline do not count as endpoint failures. Recovery uses incoming traffic;
 * there are no background probe requests. With no eligible healthy node, the
 * gateway returns 503. A probe cancellation releases its slot without adding
 * another cooldown; a transport failure restarts the cooldown.
 *
 * <h2>Example JSON configuration</h2>
 * <pre>{@code
 * {
 *   "maxRequestBodyBytes": 67108864,
 *   "proxyClientConfig": {
 *     "maxPoolSizePerEndpoint": 32,
 *     "eventLoopGroupThreads": 8,
 *     "responseTimeout": 30000,
 *     "connectTimeout": 3000,
 *     "endpointFailureThreshold": 3,
 *     "endpointRecoveryDelay": 5000
 *   },
 *   "proxyDebug": {
 *     "enabled": false,
 *     "sampleRate": 0.0
 *   }
 * }
 * }</pre>
 */
public class GatewayConfig implements Serializable {

	/** Creates a gateway configuration with its default settings. */
	public GatewayConfig() {
	}

	private static final long serialVersionUID = 4451319399339649492L;

	/** Default maximum request body bytes. */
	public static final long DEFAULT_MAX_REQUEST_BODY_BYTES = 8L * 1024 * 1024;
	// Zero also represents an absent field in previously serialized configurations.
	/** Maximum request body bytes. */
	private long maxRequestBodyBytes;
	/**
	 * Local file used to look up gateway source countries.
	 */
	private String trafficCountryFile;
	/**
	 * Whether this gateway serves its aggregated OpenAPI document.
	 */
	private boolean openApiEnabled;
	/**
	 * Whether this gateway serves the Swagger UI.
	 */
	private boolean swaggerUiEnabled;

    /** Built-in selection policy for eligible upstreams. */
    public enum LoadBalancingPolicy {
        /** Select an eligible node uniformly. */
        RANDOM,
        /** Compare two distinct eligible endpoints using this gateway's active request counts. */
        LEAST_LOADED_OF_TWO
    }

    private LoadBalancingPolicy loadBalancingPolicy;
    private boolean rerouteOnEndpointQueueFull;

    /** {@return the built-in policy, defaulting to random selection} */
    public LoadBalancingPolicy getLoadBalancingPolicy() {
        return loadBalancingPolicy == null ? LoadBalancingPolicy.RANDOM : loadBalancingPolicy;
    }

    /** @param policy built-in policy, or null to use random selection */
    public void setLoadBalancingPolicy(LoadBalancingPolicy policy) { loadBalancingPolicy = policy; }

    /** {@return whether an unsent request may use a spare upstream when its endpoint queue fills} */
    public boolean isRerouteOnEndpointQueueFull() { return rerouteOnEndpointQueueFull; }

    /** @param enabled whether to try another eligible endpoint without waiting in a second queue */
    public void setRerouteOnEndpointQueueFull(boolean enabled) { rerouteOnEndpointQueueFull = enabled; }

	/** {@return whether the Gateway serves its aggregated OpenAPI document} */
	public boolean isOpenApiEnabled() { return openApiEnabled; }

	/**
	 * Enables or disables the Gateway OpenAPI endpoint.
	 *
	 * @param enabled whether this feature is enabled
	 */
	public void setOpenApiEnabled(boolean enabled) { openApiEnabled = enabled; }

	/** {@return whether Swagger UI is configured for the Gateway} */
	public boolean isSwaggerUiEnabled() { return swaggerUiEnabled; }

	/**
	 * Enables or disables Swagger UI when the Gateway OpenAPI endpoint is enabled.
	 *
	 * @param enabled whether this feature is enabled
	 */
	public void setSwaggerUiEnabled(boolean enabled) { swaggerUiEnabled = enabled; }

	/**
	 * Returns the optional local IP-to-country CSV path used for gateway traffic summaries.
	 *
	 * @return the configured country lookup file, or {@code null} when unset
	 */
	public String getTrafficCountryFile() {
		return trafficCountryFile;
	}

	/**
	 * Sets the opt-in local CSV path. Null or blank leaves public addresses unclassified.
	 *
	 * @param trafficCountryFile the path to the country lookup data file
	 */
	public void setTrafficCountryFile(String trafficCountryFile) {
		this.trafficCountryFile = trafficCountryFile == null || trafficCountryFile.isBlank()
				? null : trafficCountryFile.strip();
	}

	/** {@return the maximum request body bytes} */
	public long getMaxRequestBodyBytes() {
		return maxRequestBodyBytes == 0 ? DEFAULT_MAX_REQUEST_BODY_BYTES : maxRequestBodyBytes;
	}

	/**
	 * Sets the maximum request body bytes.
	 *
	 * @param maxRequestBodyBytes new maximum request body bytes
	 */
	@JsonSetter(nulls = Nulls.SKIP)
	public void setMaxRequestBodyBytes(long maxRequestBodyBytes) {
		if (maxRequestBodyBytes < 1) {
			throw new IllegalArgumentException("maxRequestBodyBytes must be positive");
		}
		this.maxRequestBodyBytes = maxRequestBodyBytes;
	}

	/**
	 * Upstream proxy client configuration (connection pool, timeouts, SSL).
	 * <p>
	 * When {@code null}, a default {@link HttpClientConfig} is used with all
	 * auto-computed values.
	 */
	private HttpClientConfig proxyClientConfig;

	/**
	 * Proxy debug logging / metrics sampling configuration (optional).
	 * Deserialized from JSON via Json.decodeValue in ApplicationInitializer.
	 */
	private ProxyDebugConfig proxyDebug;

	/** {@return the proxy client configuration} */
	public HttpClientConfig getProxyClientConfig() {
		return proxyClientConfig;
	}

	/**
	 * Sets the proxy client configuration.
	 *
	 * @param proxyClientConfig new proxy client configuration
	 */
	@JsonDeserialize(using = GatewayProxyClientDeserializer.class)
	public void setProxyClientConfig(HttpClientConfig proxyClientConfig) {
		this.proxyClientConfig = proxyClientConfig;
	}

	/** {@return the proxy debug} */
	public ProxyDebugConfig getProxyDebug() {
		return proxyDebug;
	}

	/**
	 * Sets the proxy debug.
	 *
	 * @param proxyDebug new proxy debug
	 */
	public void setProxyDebug(ProxyDebugConfig proxyDebug) {
		this.proxyDebug = proxyDebug;
	}

	/**
	 * Returns a {@link GatewayConfig} with safe defaults:
	 * <ul>
	 *   <li>No explicit proxy-client config (auto pool sizing applies).</li>
	 *   <li>Proxy debug logging disabled.</li>
	 * </ul>
	 *
	 * @return the default
	 */
	public static GatewayConfig getDefault() {
		GatewayConfig cfg = new GatewayConfig();
		cfg.setProxyDebug(ProxyDebugConfig.disabled());
		return cfg;
	}

}
