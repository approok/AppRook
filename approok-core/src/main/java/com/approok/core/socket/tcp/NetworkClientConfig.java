package com.approok.core.socket.tcp;

import com.approok.core.tls.SSLNetworkConfig;
import io.netty.bootstrap.AbstractBootstrap;
import io.netty.channel.ChannelOption;

import java.util.Set;

/** Network and TLS settings used to create a client connection. */
public class NetworkClientConfig extends SSLNetworkConfig {

	private static final long serialVersionUID = 6331454039507028655L;

	private int maxInboundFrameBytes;

	/** {@return the inbound serialized frame limit, or zero for legacy behavior} */
	public int getMaxInboundFrameBytes() {
		return maxInboundFrameBytes;
	}

	/**
	 * Sets the maximum serialized body size, excluding the TCP delimiter.
	 *
	 * @param maxInboundFrameBytes positive byte limit, or zero to leave the legacy transport limit unset
	 * @return this configuration
	 */
	public NetworkClientConfig setMaxInboundFrameBytes(int maxInboundFrameBytes) {
		if (maxInboundFrameBytes < 0) throw new IllegalArgumentException("TCP frame limit cannot be negative");
		this.maxInboundFrameBytes = maxInboundFrameBytes;
		return this;
	}

	/**
	 * The default value of connect timeout = 2000 ms
	 */
	public static final int DEFAULT_CONNECT_TIMEOUT = 2 * 1000;

	/**
	 * The default value of server response timeout = 60000 ms
	 */
	public static final int DEFAULT_RESPONSE_TIMEOUT = 60 * 1000;

	/**DEFAULT_HEADER_CONNECTION
	 * The default value of whether all servers (SSL/TLS) should be trusted = false
	 */
	public static final boolean DEFAULT_TRUST_ALL = false;

	/**
	 * The default value for reconnect attempts = 0
	 */
	public static final int DEFAULT_RECONNECT_ATTEMPTS = 0;

	/**
	 * The default value for reconnect interval = 2000 ms
	 */
	public static final long DEFAULT_RECONNECT_INTERVAL = 2000;

	/**
	 * Default value to determine hostname verification algorithm hostname
	 * verification (for SSL/TLS) = ""
	 */
	public static final String DEFAULT_HOSTNAME_VERIFICATION_ALGORITHM = "";

	/**
	 * The default event loop group thread count= 3
	 */
	public static final int DEFAULT_EVENT_LOOP_GROUP_THREADS = 3;

	/** Connection timeout in milliseconds. */
	private int connectTimeout = DEFAULT_CONNECT_TIMEOUT;
	/** Response timeout. */
	private int responseTimeout = DEFAULT_RESPONSE_TIMEOUT;
	/** Event loop group threads. */
	private int eventLoopGroupThreads = DEFAULT_EVENT_LOOP_GROUP_THREADS;
	/** Whether the client is configured to trust all peer certificates. */
	private boolean trustAll = DEFAULT_TRUST_ALL;
	/** Maximum number of reconnect attempts. */
	private int reconnectAttempts = DEFAULT_RECONNECT_ATTEMPTS;
	/** Delay between reconnect attempts in milliseconds. */
	private long reconnectInterval = DEFAULT_RECONNECT_INTERVAL;
	/** Algorithm used for TLS endpoint identification. */
	private String hostnameVerificationAlgorithm = DEFAULT_HOSTNAME_VERIFICATION_ALGORITHM;
	/** Ordered application protocol names for TLS negotiation. */
	private Set<String> applicationLayerProtocols = DEFAULT_ENABLED_SECURE_TRANSPORT_PROTOCOLS;

	/** Proxy configuration. */
	private ProxyConfig proxyConfig;
	private final transient ClusterMessageDecoder clusterMessages;
	private final transient boolean discovery;

	boolean discoveryChannel() { return discovery; }

	/**
	 * Creates a network client configuration from the supplied instance.
	 *
	 * @param other source instance
	 */
	public NetworkClientConfig(SSLNetworkConfig other) {
		this(other, other instanceof NetworkClientConfig client ? client.clusterMessages : null,
				other instanceof com.approok.core.cluster.discovery.DiscoveryConfig
						|| other instanceof NetworkClientConfig source && source.discovery);
	}

	private NetworkClientConfig(SSLNetworkConfig other, ClusterMessageDecoder clusterMessages, boolean discovery) {
		super(other);
		this.clusterMessages = clusterMessages;
		this.discovery = discovery;
		if (other instanceof NetworkClientConfig client) {
			maxInboundFrameBytes = client.maxInboundFrameBytes;
			connectTimeout = client.connectTimeout;
			responseTimeout = client.responseTimeout;
			eventLoopGroupThreads = client.eventLoopGroupThreads;
			trustAll = client.trustAll;
			reconnectAttempts = client.reconnectAttempts;
			reconnectInterval = client.reconnectInterval;
			hostnameVerificationAlgorithm = client.hostnameVerificationAlgorithm;
			applicationLayerProtocols = client.applicationLayerProtocols == null ? null
					: new java.util.HashSet<>(client.applicationLayerProtocols);
			proxyConfig = client.proxyConfig;
		}
	}

	/** Creates a network client configuration with its default settings. */
	public NetworkClientConfig() {
		clusterMessages = null;
		discovery = false;
	}

	/**
	 * Copies the settings for a cluster communication client. The copy retains its
	 * inbound message policy for the lifetime of any client constructed from it.
	 *
	 * @param requirePeerAuthentication whether to require mutual TLS before reading messages
	 * @param allowedSerializedTypes exact trusted class names in either transport mode
	 * @return independently configured cluster client settings
	 */
	public NetworkClientConfig withClusterMessagePolicy(boolean requirePeerAuthentication, Set<String> allowedSerializedTypes) {
		return new NetworkClientConfig(this, new ClusterMessageDecoder(requirePeerAuthentication, allowedSerializedTypes), false);
	}

	/** {@return a discovery client copy with only built-in message types and its reserved capacity} */
	public NetworkClientConfig withDiscoveryMessagePolicy() {
		if (!discovery) throw new IllegalStateException("Expected discovery client settings");
		return new NetworkClientConfig(this, new ClusterMessageDecoder(isSsl(), Set.of()), true);
	}

	ClusterMessageDecoder clusterMessages() {
		return clusterMessages;
	}

	@Override
	public void initSocketWorker(AbstractBootstrap<?, ?> bootstrap, boolean domainSocket) {
		super.initSocketWorker(bootstrap, domainSocket);
		bootstrap.option(ChannelOption.CONNECT_TIMEOUT_MILLIS, getConnectTimeout());
	}

	/**
	 * Returns the connection timeout in milliseconds.
	 *
	 *
	 * @return the value of connect timeout
	 */
	public int getConnectTimeout() {
		return connectTimeout;
	}

	/**
	 * Set the connect timeout
	 *
	 * @param connectTimeout connect timeout, in milliseconds
	 * @return for fluently coding
	 */
	public NetworkClientConfig setConnectTimeout(int connectTimeout) {
		this.connectTimeout = connectTimeout;
		return this;
	}

	/**
	 * Checks whether this client trusts all peer certificates.
	 *
	 *
	 * @return true if all server certificates should be trusted
	 */
	public boolean isTrustAll() {
		return trustAll;
	}

	/**
	 * Set whether all server certificates should be trusted
	 *
	 * @param trustAll true if all should be trusted
	 * @return for fluently coding
	 */
	public NetworkClientConfig setTrustAll(boolean trustAll) {
		this.trustAll = trustAll;
		return this;
	}

	/**
	 * Get the value of reconnect attempts
	 *
	 * @return the maximum number of reconnect attempts
	 */
	public int getReconnectAttempts() {
		return reconnectAttempts;
	}

	/**
	 * Set the value of reconnect attempts
	 *
	 * @param reconnectAttempts the maximum number of reconnect attempts
	 * @return for fluently coding
	 */
	public NetworkClientConfig setReconnectAttempts(int reconnectAttempts) {
		if (reconnectAttempts < -1) {
			throw new IllegalArgumentException("reconnect attempts must be >= -1");
		}
		this.reconnectAttempts = reconnectAttempts;
		return this;
	}

	/**
	 * Get the value of reconnect interval
	 *
	 * @return the delay between reconnect attempts in milliseconds
	 */
	public long getReconnectInterval() {
		return reconnectInterval;
	}

	/**
	 * Set the reconnect interval
	 *
	 * @param reconnectInterval the interval between attempts in milliseconds
	 * @return for fluently coding
	 */
	public NetworkClientConfig setReconnectInterval(long reconnectInterval) {
		if (reconnectInterval < 1) {
			throw new IllegalArgumentException("reconnect interval must be >= 1");
		}
		this.reconnectInterval = reconnectInterval;
		return this;
	}

	/**
	 * Get the value of the hostname verification algorithm
	 *
	 * @return the algorithm used for TLS endpoint identification
	 */
	public String getHostnameVerificationAlgorithm() {
		return hostnameVerificationAlgorithm;
	}

	/**
	 * Set the hostname verification algorithm interval To disable hostname
	 * verification, set hostnameVerificationAlgorithm to an empty String
	 *
	 * @param hostnameVerificationAlgorithm should be HTTPS, LDAPS or an empty
	 *                                      String
	 * @return for fluently coding
	 */
	public NetworkClientConfig setHostnameVerificationAlgorithm(String hostnameVerificationAlgorithm) {
		this.hostnameVerificationAlgorithm = hostnameVerificationAlgorithm;
		return this;
	}

	/**
	 * Get the list of application-layer protocols send during the Application-Layer
	 * Protocol Negotiation.
	 *
	 * @return the ordered application protocol names for TLS negotiation
	 */
	public Set<String> getApplicationLayerProtocols() {
		return applicationLayerProtocols;
	}

	/**
	 * Set the list of application-layer protocols to provide to the server during
	 * the Application-Layer Protocol Negotiation.
	 *
	 * @param applicationLayerProtocols the supported application-layer protocols
	 * @return this network client configuration
	 */
	public NetworkClientConfig setApplicationLayerProtocols(Set<String> applicationLayerProtocols) {
		this.applicationLayerProtocols = applicationLayerProtocols;
		return this;
	}

	/** {@return the event loop group threads} */
	public int getEventLoopGroupThreads() {
		return eventLoopGroupThreads;
	}

	/**
	 * Sets the event loop group threads.
	 *
	 * @param eventLoopGroupThreads new event loop group threads
	 */
	public void setEventLoopGroupThreads(int eventLoopGroupThreads) {
		this.eventLoopGroupThreads = eventLoopGroupThreads;
	}

	/** {@return the proxy configuration} */
	public ProxyConfig getProxyConfig() {
		return proxyConfig;
	}

	/**
	 * Sets the proxy configuration.
	 *
	 * @param proxyConfig new proxy configuration
	 */
	public void setProxyConfig(ProxyConfig proxyConfig) {
		this.proxyConfig = proxyConfig;
	}

	/**
	 * Gets server response time out in milliseconds
	 *
	 * @return the response timeout
	 */
	public int getResponseTimeout() {
		return responseTimeout;
	}

	/**
	 * Sets server response time out in milliseconds
	 *
	 * @param responseTimeout new response timeout
	 */
	public void setResponseTimeout(int responseTimeout) {
		this.responseTimeout = responseTimeout;
	}

}
