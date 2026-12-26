package com.approok.core.socket.spi;

import com.approok.core.tls.SSLNetworkConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPServerConfig;
import io.netty.handler.ssl.ClientAuth;

import java.util.Set;

/** Network and TLS settings for cluster communications. */
public class CommunicationSpiConfig extends SSLNetworkConfig {

	private static final long serialVersionUID = -2932797052999013298L;

	/**
	 * Default local {@link SocketAddress} for cluster communication.
	 */
	public static final SocketAddress DEFAULT_SERVER_ADDRESS = SocketAddress
			.inetSocketAddress(TCPServerConfig.DEFAULT_PORT, TCPServerConfig.DEFAULT_HOST);

	/**
	 * Default tcp message response timeout in milliseconds (value is
	 * {@code 1000}).
	 */
	public static final int DEFAULT_MESSAGE_RESPONSE_TIMEOUT = 1000;

	/** Default reconnect attempts count (value is {@code 10}). */
	public static final int DEFAULT_RECONNECT_COUNT = 0;

	/**
	 * Default delay between attempts to connect to the cluster in milliseconds
	 * (value is {@code 2000}).
	 */
	public static final int DEFAULT_RECONNECT_DELAY = 2000;

	/** Timeout for message response */
	private int messageResponseTimeout = DEFAULT_MESSAGE_RESPONSE_TIMEOUT;

	/** Connection timeout in milliseconds. */
	private int connectTimeout = NetworkClientConfig.DEFAULT_CONNECT_TIMEOUT;
	/** Whether the client is configured to trust all peer certificates. */
	private boolean trustAll = NetworkClientConfig.DEFAULT_TRUST_ALL;
	/** Maximum number of reconnect attempts. */
	private int reconnectAttempts = NetworkClientConfig.DEFAULT_RECONNECT_ATTEMPTS;
	/** Delay between reconnect attempts in milliseconds. */
	private long reconnectInterval = NetworkClientConfig.DEFAULT_RECONNECT_INTERVAL;
	/** Algorithm used for TLS endpoint identification. */
	private String hostnameVerificationAlgorithm = NetworkClientConfig.DEFAULT_HOSTNAME_VERIFICATION_ALGORITHM;
	/** Ordered application protocol names for TLS negotiation. */
	private Set<String> applicationLayerProtocols = NetworkClientConfig.DEFAULT_APPLICATION_PROTECOLS_NAMES;

	/** Accept backlog. */
	private int acceptBacklog = TCPServerConfig.DEFAULT_ACCEPT_BACKLOG;
	/** Client auth. */
	private ClientAuth clientAuth = TCPServerConfig.DEFAULT_CLIENT_AUTH;
	/** Sni. */
	private boolean sni = TCPServerConfig.DEFAULT_SNI;
	private int maxInboundFrameBytes;

	private boolean requirePeerAuthentication;
	private volatile Set<String> allowedSerializedTypes = Set.of();
	private transient boolean typesFrozen;

	/** {@return whether cluster communication requires mutually authenticated TLS} */
	public boolean isRequirePeerAuthentication() {
		return requirePeerAuthentication;
	}

	/**
	 * Requires a cluster key store and an explicit cluster trust store on both sides.
	 * Legacy deployments keep their configured transport until this option is enabled.
	 *
	 * @param requirePeerAuthentication whether to authenticate cluster peers before reading messages
	 * @return this communication configuration
	 */
	public CommunicationSpiConfig setRequirePeerAuthentication(boolean requirePeerAuthentication) {
		this.requirePeerAuthentication = requirePeerAuthentication;
		return this;
	}

	/** {@return the exact application class names allowed in cluster messages} */
	public Set<String> getAllowedSerializedTypes() {
		return allowedSerializedTypes == null ? Set.of() : allowedSerializedTypes;
	}

	/**
	 * Sets the application types allowed in cluster messages and their Java-serialized bodies.
	 * Before startup, list each trusted serializable class by binary name, including nested values.
	 * For example, use {@code Set.of(Order.class.getName(), Item.class.getName())}.
	 * This applies equally to mutual TLS and development loopback connections.
	 *
	 * @param allowedSerializedTypes additional class names to allow
	 * @return this communication configuration
	 */
	public synchronized CommunicationSpiConfig setAllowedSerializedTypes(Set<String> allowedSerializedTypes) {
		if (typesFrozen) throw new IllegalStateException("Cluster message types are fixed at startup");
		this.allowedSerializedTypes = Set.copyOf(allowedSerializedTypes);
		return this;
	}

	synchronized void validatePeerAuthentication() {
		checkPeerSettings();
		allowedSerializedTypes = Set.copyOf(getAllowedSerializedTypes());
		typesFrozen = true;
	}

	private void checkPeerSettings() {
		if (!requirePeerAuthentication) return;
		var server = getServerConfig();
		var client = getClientConfig();
		if (!server.isSsl() || server.getClientAuth() != ClientAuth.REQUIRE
				|| server.getKeyStoreConfig() == null || server.getTrustStoreConfig() == null
				|| !client.isSsl() || client.isTrustAll()
				|| client.getKeyStoreConfig() == null || client.getTrustStoreConfig() == null) {
			throw new IllegalArgumentException(
					"Cluster peer authentication requires TLS, client certificates, and explicit key and trust stores");
		}
	}

	/** Local address. */
	private SocketAddress localAddress;

	/** Server configuration. */
	protected TCPServerConfig mServerConfig;
	/** Client configuration. */
	protected NetworkClientConfig mClientConfig;

	/** Creates a communication spi configuration with its default settings. */
	public CommunicationSpiConfig() {

	}

	/**
	 * Creates a communication spi configuration with the supplied address.
	 *
	 * @param address address for this operation
	 */
	public CommunicationSpiConfig(SocketAddress address) {
		localAddress = address;
	}

	/**
	 * Builds the TCP client settings on first access and reuses them on subsequent calls.
	 *
	 * @return client configuration cached by this object
	 */
	public NetworkClientConfig getClientConfig() {
		if (mClientConfig == null) {
			mClientConfig = new NetworkClientConfig(this);
			mClientConfig.setMaxInboundFrameBytes(getMaxInboundFrameBytes());
			mClientConfig.setConnectTimeout(connectTimeout);
			mClientConfig.setTrustAll(trustAll);
			mClientConfig.setReconnectAttempts(reconnectAttempts);
			mClientConfig.setReconnectInterval(reconnectInterval);
			mClientConfig.setHostnameVerificationAlgorithm(hostnameVerificationAlgorithm);
			mClientConfig.setApplicationProtocols(applicationLayerProtocols);
		}

		return mClientConfig;
	}

	/**
	 * Builds the TCP server settings on first access and reuses them on subsequent calls.
	 *
	 * @return server configuration cached by this object
	 */
	public TCPServerConfig getServerConfig() {
		if (mServerConfig == null) {
			mServerConfig = new TCPServerConfig(this);
			if (localAddress != null) {
				mServerConfig.setPort(localAddress.port());
				mServerConfig.setHost(localAddress.host() == null ? localAddress.hostName() : localAddress.host());
			}
			mServerConfig.setMaxInboundFrameBytes(getMaxInboundFrameBytes());
			mServerConfig.setAcceptBacklog(acceptBacklog);
			mServerConfig.setClientAuth(clientAuth);
			mServerConfig.setSni(sni);
		}

		return mServerConfig;
	}

	/** {@return the finite frame size used when the channel has no explicit limit} */
	protected int defaultFrameBytes() {
		return 8 * 1024 * 1024;
	}

	/** {@return the inbound serialized frame limit in bytes, excluding framing} */
	public int getMaxInboundFrameBytes() {
		return maxInboundFrameBytes == 0 ? defaultFrameBytes() : maxInboundFrameBytes;
	}

	/**
	 * Sets the maximum inbound serialized message size for cluster TCP connections.
	 * Configure before starting the listener or opening connections.
	 *
	 * @param maxInboundFrameBytes positive byte limit excluding the delimiter, or zero for the channel default
	 * @return this communication configuration
	 */
	public CommunicationSpiConfig setMaxInboundFrameBytes(int maxInboundFrameBytes) {
		if (maxInboundFrameBytes < 0) throw new IllegalArgumentException("TCP frame limit cannot be negative");
		this.maxInboundFrameBytes = maxInboundFrameBytes;
		if (mServerConfig != null) mServerConfig.setMaxInboundFrameBytes(getMaxInboundFrameBytes());
		if (mClientConfig != null) mClientConfig.setMaxInboundFrameBytes(getMaxInboundFrameBytes());
		return this;
	}

	/**
	 * Get the message response timeout in milliseconds
	 *
	 * @return the message response timeout in milliseconds
	 */
	public int getMessageResponseTimeout() {
		return messageResponseTimeout;
	}

	/**
	 * Set the message response timeout in milliseconds
	 *
	 * @param messageResponseTimeout in milliseconds
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setMessageResponseTimeout(int messageResponseTimeout) {
		this.messageResponseTimeout = messageResponseTimeout;
		return this;
	}

	/**
	 * Get the connection timeout
	 * 
	 * @return {@link Integer} in milliseconds
	 */
	public int getConnectTimeout() {
		return connectTimeout;
	}

	/**
	 * Set the network connection timeout in milliseconds
	 *
	 * @param connectTimeout connection timeout in milliseconds
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setConnectTimeout(int connectTimeout) {
		this.connectTimeout = connectTimeout;
		return this;
	}

	/**
	 * Checks whether the client is configured to trust all peer certificates.
	 *
	 * @return whether trust-all is enabled
	 */
	public boolean isTrustAll() {
		return trustAll;
	}

	/**
	 * Sets whether the client is configured to trust all peer certificates.
	 *
	 * @param trustAll whether to enable trust-all
	 * @return this communication configuration
	 */
	public CommunicationSpiConfig setTrustAll(boolean trustAll) {
		this.trustAll = trustAll;
		return this;
	}

	/**
	 * Get the number of reconnect attempts
	 *
	 * @return the maximum number of reconnect attempts
	 */
	public int getReconnectAttempts() {
		return reconnectAttempts;
	}

	/**
	 * Set the number of reconnect attempts to re connect if the any connection
	 * unexpectedly closed
	 *
	 * @param reconnectAttempts the maximum number of reconnect attempts
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setReconnectAttempts(int reconnectAttempts) {
		this.reconnectAttempts = reconnectAttempts;
		return this;
	}

	/**
	 * Get reconnect delay for each reconnect attempts
	 * 
	 * @return {@link Long} in milliseconds
	 */
	public long getReconnectInterval() {
		return reconnectInterval;
	}

	/**
	 * Set reconnect delay for each reconnect attempts
	 *
	 * @param reconnectInterval the delay between attempts in milliseconds
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setReconnectInterval(long reconnectInterval) {
		this.reconnectInterval = reconnectInterval;
		return this;
	}

	/** {@return the algorithm used for TLS endpoint identification} */
	public String getHostnameVerificationAlgorithm() {
		return hostnameVerificationAlgorithm;
	}

	/**
	 * Sets the algorithm used for TLS endpoint identification.
	 *
	 * @param hostnameVerificationAlgorithm algorithm used for TLS endpoint identification
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setHostnameVerificationAlgorithm(String hostnameVerificationAlgorithm) {
		this.hostnameVerificationAlgorithm = hostnameVerificationAlgorithm;
		return this;
	}

	/** {@return the ordered application protocol names for TLS negotiation} */
	public Set<String> getApplicationLayerProtocols() {
		return applicationLayerProtocols;
	}

	/**
	 * Sets the ordered application protocol names for TLS negotiation.
	 *
	 * @param applicationLayerProtocols ordered application protocol names for TLS negotiation
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setApplicationLayerProtocols(Set<String> applicationLayerProtocols) {
		this.applicationLayerProtocols = applicationLayerProtocols;
		return this;
	}

	/** {@return the accept backlog} */
	public int getAcceptBacklog() {
		return acceptBacklog;
	}

	/**
	 * Sets the accept backlog.
	 *
	 * @param acceptBacklog new accept backlog
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setAcceptBacklog(int acceptBacklog) {
		this.acceptBacklog = acceptBacklog;
		return this;
	}

	/** {@return the client auth} */
	public ClientAuth getClientAuth() {
		return clientAuth;
	}

	/**
	 * Sets the client auth.
	 *
	 * @param clientAuth new client auth
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setClientAuth(ClientAuth clientAuth) {
		this.clientAuth = clientAuth;
		return this;
	}

	/** {@return whether sni is set} */
	public boolean isSni() {
		return sni;
	}

	/**
	 * Sets the sni.
	 *
	 * @param sni new sni
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setSni(boolean sni) {
		this.sni = sni;
		return this;
	}

	/** {@return the local address} */
	public SocketAddress getLocalAddress() {
		return localAddress;
	}

	/**
	 * Sets the local address.
	 *
	 * @param localAddress new local address
	 * @return this communication spi configuration
	 */
	public CommunicationSpiConfig setLocalAddress(SocketAddress localAddress) {
		this.localAddress = localAddress;
		return this;
	}

	@Override
	public SSLNetworkConfig setSsl(boolean ssl) {
		return super.setSsl(ssl);
	}

}
