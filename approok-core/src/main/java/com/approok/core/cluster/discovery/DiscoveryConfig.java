package com.approok.core.cluster.discovery;

import com.approok.core.documentation.DiscoveryDocumentationConfig;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.tls.SSLNetworkConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.core.utils.UtilNetwork;
import io.netty.handler.ssl.ClientAuth;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.*;

/** Network and service settings used by cluster discovery. */
public class DiscoveryConfig extends CommunicationSpiConfig {

	private static final long serialVersionUID = 225627886498700841L;

	/** Default discovery type. */
	public static final DiscoveryType DEFAULT_DISCOVERY_TYPE = DiscoveryType.TCP;

	/** Default message response timeout. */
	public static final int DEFAULT_MESSAGE_RESPONSE_TIMEOUT = 1000;

	/** Default port to listen (value is {@code 45300}). */
	public static final int DEFAULT_PORT = 45300;

	/** Default host to be server bind (value is {@code 0.0.0.0 }). */
	public static final String DEFAULT_HOST = "0.0.0.0";

	/**
	 * Default local {@link SocketAddress} for discovery.
	 */
	public static final SocketAddress DEFAULT_SERVER_ADDRESS = SocketAddress.inetSocketAddress(DEFAULT_PORT,
			DEFAULT_HOST);

	/**
	 * Default remote address port range for discovery request (value is
	 * {@code 10}).
	 */
	public static final int DEFAULT_REMOTE_PORT_RANGE = 10;

	/** Discovery type. */
	private DiscoveryType discoveryType = DEFAULT_DISCOVERY_TYPE;

	@Override
	protected int defaultFrameBytes() {
		return discoveryType == DiscoveryType.HTTP ? 1024 * 1024 : 256 * 1024;
	}
	private boolean reconnectAttemptsConfigured;
	private int joinStatusOverloadRetries;

	/** {@return the number of retries allowed for overloaded HTTP join status reads, zero by default} */
	public int getJoinStatusOverloadRetries() { return joinStatusOverloadRetries; }

	/**
	 * Opt in to bounded retries of read-only status checks within the original join timeout.
	 * @param retries additional attempts, from zero to three
	 * @return this configuration
	 */
	public DiscoveryConfig setJoinStatusOverloadRetries(int retries) {
		if (retries < 0 || retries > 3) throw new IllegalArgumentException("Invalid join status retry limit");
		joinStatusOverloadRetries = retries;
		return this;
	}

	/**
	 * Controls which channel documentation the discovery endpoint serves.
	 */
	private DiscoveryDocumentationConfig documentation;

	/**
	 * Optional publication settings on an HTTP discovery server.
	 *
	 * @return the configured documentation settings
	 */
	public DiscoveryDocumentationConfig getDocumentation() { return documentation; }

	/**
	 * Selects how the active HTTP discovery server exposes channel documents.
	 *
	 * @param documentation the configuration for publishing API documentation
	 */
	public void setDocumentation(DiscoveryDocumentationConfig documentation) {
		this.documentation = documentation;
	}

	/** Remote port. */
	private int remotePort = DEFAULT_REMOTE_PORT_RANGE;

	/**
	 * Default HTTP discovery heartbeat Frequency in milliseconds (value is
	 * {@code  10000}).
	 */
	public static final long DEFAULT_HTTP_DISCOVERY_HEARTHBEAT_FREQUENCY = 10000;

	/** IP addresses. */
	private Collection<String> ips;

	/** Subnets. */
	private Collection<String> subnets;

	/**
	 * Http discovery server address
	 * <p>
	 * Required if the {@link #getDiscoveryType()} is set {@link DiscoveryType#HTTP}
	 */

	private String discoveryServerAddress;

	/**
	 * HTTP discovery server configuration
	 * <p>
	 * If this configuration is not null and {@link #getDiscoveryType()} is
	 * {@link DiscoveryType#HTTP}, the discovery service starts a
	 * HTTP/s server for the cluster discovering
	 */
	@JsonIgnore
	private AbstractTCPServerConfig httpDiscoveryServerConfig;

	/**
	 * Optional HTTP discovery client configuration.
	 * <p>
	 * If null, HTTP discovery implementations should apply safe defaults.
	 */
	@JsonIgnore
	private NetworkClientConfig httpDiscoveryClientConfig;

	/** Creates a discovery configuration with its default settings. */
	public DiscoveryConfig() {
	}

	/**
	 * Creates a discovery configuration with the supplied address.
	 *
	 * @param address address for this operation
	 */
	public DiscoveryConfig(SocketAddress address) {
		super(address);
	}

	/**
	 * Gets all remote address
	 *
	 * Collect remote address from {@link #ips and #subnets}
	 *
	 * @return {@link List<SocketAddress>}
	 * @throws Exception the requested remote address cannot be obtained
	 */
	public List<SocketAddress> getRemoteAddress() throws Exception {

		try {
			List<SocketAddress> result = new ArrayList<SocketAddress>();
			if (getSubnets() != null) {
				for (String subnet : getSubnets()) {

					if (!subnet.contains(":")) {
						subnet = subnet + ":" + DEFAULT_PORT + ".." + DEFAULT_PORT + DEFAULT_REMOTE_PORT_RANGE;
					}

					Enumeration<NetworkInterface> networkInterfaces = NetworkInterface.getNetworkInterfaces();

					List<String> localAddress = new ArrayList<String>();
					while (networkInterfaces.hasMoreElements()) {
						NetworkInterface networkInterface = (NetworkInterface) networkInterfaces.nextElement();
						Enumeration<InetAddress> inetAddresses = networkInterface.getInetAddresses();
						while (inetAddresses.hasMoreElements()) {
							InetAddress inetAddress = (InetAddress) inetAddresses.nextElement();
							if (inetAddress instanceof Inet4Address ipa) {
								localAddress.add(ipa.getHostAddress());
							}

						}
					}

					List<SocketAddress> ips = UtilNetwork.getSocketAddressesFromSubnet(subnet);

					for (SocketAddress socketAddress : ips) {
						if (!localAddress.contains(socketAddress.host()) || socketAddress.port() != getLocalAddress().port()) {
							result.add(socketAddress);
						}
					}

				}
			}

			if (getIps() != null) {
				for (String ip : getIps()) {
					result.addAll(UtilNetwork.getSocketAddressesFromIP(ip));
				}
			}

			return result;
		} catch (Exception e) {
			throw e;
		}

	}

	/**
	 * Returns the addresses to scan for peer discovery.
	 *
	 * @return the IP addresses
	 */
	public Collection<String> getIps() {
		return ips;
	}

	/**
	 * Sets the addresses to scan for peer discovery.
	 * <p>
	 * Addresses may be represented as follows:
	 * <ul>
	 * <li>IP address (e.g. 127.0.0.1, 9.9.9.9, etc);</li>
	 * <li>IP address and port (e.g. 127.0.0.1:47500, 9.9.9.9:47501, etc);</li>
	 * <li>IP address and port range (e.g. 127.0.0.1:47500..47510,
	 * 9.9.9.9:47501..47504, etc);</li>
	 * <li>Hostname (e.g. host1.com, host2, etc);</li>
	 * <li>Hostname and port (e.g. host1.com:47500, host2:47502, etc).</li>
	 * <li>Hostname and port range (e.g. host1.com:47500..47510, host2:47502..47508,
	 * etc).</li>
	 * </ul>
	 * <p>
	 * If port is 0 or not provided then default port will be used (depends of
	 * remotePortRange configuration).
	 * <p>
	 * If port range is provided (e.g. host:port1..port2) the following should be
	 * considered:
	 * <ul>
	 * <li>{@code port1 < port2} should be {@code true};</li>
	 * <li>Both {@code port1} and {@code port2} should be greater than
	 * {@code 0}.</li>
	 * </ul>
	 *
	 * @param ips new IP addresses
	 * @return to fluently coding
	 */
	public DiscoveryConfig setIps(Collection<String> ips) {
		this.ips = ips;
		return this;
	}

	/**
	 * Get the subnets
	 *
	 * @return the subnets
	 */
	public Collection<String> getSubnets() {
		return subnets;
	}

	/**
	 * Sets the subnets to scan for peer discovery.
	 * <p>
	 * Addresses may be represented as follows:
	 * <ul>
	 * <li>Subnets (e.g. 192.168.0.0/24, 9.9.9.9/16, etc);</li>
	 * <li>Subnets and port (e.g. 127.0.0.1/24:47500, 127.0.0.1/24:47501, etc);</li>
	 * <li>IP address and port range (e.g. 127.0.0.1/24:47500..47510,
	 * 127.0.0.1/24:47501..47504, etc);</li>
	 * </ul>
	 * <p>
	 * If port is 0 or not provided then default port will be used (depends on
	 * discovery SPI configuration).
	 * <p>
	 * If port range is provided (e.g. subnet:port1..port2) the following should be
	 * considered:
	 * <ul>
	 * <li>{@code port1 < port2} should be {@code true};</li>
	 * <li>Both {@code port1} and {@code port2} should be greater than
	 * {@code 0}.</li>
	 * </ul>
	 * 
	 * @param subnets the subnets to scan
	 * @return to fluently coding
	 */
	public DiscoveryConfig setSubnets(Collection<String> subnets) {
		this.subnets = subnets;
		return this;
	}

	/** {@return the remote port} */
	public int getRemotePort() {
		return remotePort;
	}

	/**
	 * Sets the remote port.
	 *
	 * @param remotePort new remote port
	 */
	public void setRemotePort(int remotePort) {
		this.remotePort = remotePort;
	}

	@Override
	public DiscoveryConfig setMessageResponseTimeout(int messageResponseTimeout) {
		return (DiscoveryConfig) super.setMessageResponseTimeout(messageResponseTimeout);
	}

	@Override
	public DiscoveryConfig setConnectTimeout(int connectTimeout) {
		return (DiscoveryConfig) super.setConnectTimeout(connectTimeout);
	}

	@Override
	public DiscoveryConfig setTrustAll(boolean trustAll) {
		return (DiscoveryConfig) super.setTrustAll(trustAll);
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Use {@code -1} to retry until a connection succeeds.
	 * <p>
	 * Default : -1
	 */
	@Override
	public DiscoveryConfig setReconnectAttempts(int reconnectAttempts) {
		reconnectAttemptsConfigured = true;
		return (DiscoveryConfig) super.setReconnectAttempts(reconnectAttempts);
	}

	/**
	 * Returns the recovery retry limit for an already joined HTTP node.
	 * An omitted limit keeps recovering until shutdown. Explicit limits also apply to recovery.
	 * @return number of additional attempts, or -1 to retry until stopped
	 */
	public int httpRecoveryAttempts() {
		return reconnectAttemptsConfigured ? getReconnectAttempts() : -1;
	}

	/**
	 * {@inheritDoc}
	 * <p>
	 * Use {@code -1} to retry until a connection succeeds.
	 * <p>
	 * Default : -1
	 */
	@Override
	public int getReconnectAttempts() {
		return super.getReconnectAttempts();
	}

	/**
	 * {@inheritDoc}
	 */
	@Override
	public DiscoveryConfig setReconnectInterval(long reconnectInterval) {
		return (DiscoveryConfig) super.setReconnectInterval(reconnectInterval);
	}

	@Override
	public DiscoveryConfig setHostnameVerificationAlgorithm(String hostnameVerificationAlgorithm) {
		return (DiscoveryConfig) super.setHostnameVerificationAlgorithm(hostnameVerificationAlgorithm);
	}

	@Override
	public DiscoveryConfig setApplicationLayerProtocols(Set<String> applicationLayerProtocols) {
		return (DiscoveryConfig) super.setApplicationLayerProtocols(applicationLayerProtocols);
	}

	@Override
	public DiscoveryConfig setAcceptBacklog(int acceptBacklog) {
		return (DiscoveryConfig) super.setAcceptBacklog(acceptBacklog);
	}

	@Override
	public DiscoveryConfig setClientAuth(ClientAuth clientAuth) {
		return (DiscoveryConfig) super.setClientAuth(clientAuth);
	}

	@Override
	public DiscoveryConfig setSni(boolean sni) {
		return (DiscoveryConfig) super.setSni(sni);
	}

	@Override
	public DiscoveryConfig setLocalAddress(SocketAddress localAddress) {
		return (DiscoveryConfig) super.setLocalAddress(localAddress);
	}

	@Override
	public SSLNetworkConfig setSsl(boolean ssl) {
		return super.setSsl(ssl);
	}

	/**
	 * Gets the {@link DiscoveryType}
	 *
	 * @return the discovery type
	 */
	public DiscoveryType getDiscoveryType() {
		return discoveryType;
	}

	/**
	 * Sets the {@link DiscoveryType}
	 *
	 * @param discoveryType new discovery type
	 * @return to fluently coding
	 */
	public DiscoveryConfig setDiscoveryType(DiscoveryType discoveryType) {
		int previous = getMaxInboundFrameBytes();
		this.discoveryType = discoveryType;
		if (previous != getMaxInboundFrameBytes()) setMaxInboundFrameBytes(0);
		return this;
	}

	/**
	 * Gets HTTP discovery server address
	 * <p>
	 * Required if the {@link #getDiscoveryType()} is set {@link DiscoveryType#HTTP}
	 *
	 * @return the discovery server address
	 */
	public String getDiscoveryServerAddress() {
		return discoveryServerAddress;
	}

	/**
	 * Sets HTTP discovery server address
	 * <p>
	 * Required if the {@link #getDiscoveryType()} is set {@link DiscoveryType#HTTP}
	 *
	 * @param discoveryServerAddress new discovery server address
	 * @return to fluently coding
	 */
	public DiscoveryConfig setDiscoveryServerAddress(String discoveryServerAddress) {
		this.discoveryServerAddress = discoveryServerAddress;
		return this;
	}

	/**
	 * Gets HTTP discovery server configuration
	 * <p>
	 * If this configuration is not null and {@link #getDiscoveryType()} is
	 * {@link DiscoveryType#HTTP}, the discovery service starts a
	 * HTTP/s server for the cluster discovering
	 *
	 * @return the HTTP discovery server configuration
	 */
	public AbstractTCPServerConfig getHttpDiscoveryServerConfig() {
		return httpDiscoveryServerConfig;
	}

	/**
	 * Sets HTTP discovery server configuration
	 * <p>
	 * If this configuration is not null and {@link #getDiscoveryType()} is
	 * {@link DiscoveryType#HTTP}, the discovery service starts a
	 * HTTP/s server for the cluster discovering
	 *
	 * @param httpDiscoveryServerConfig new HTTP discovery server configuration
	 * @return to fluently coding
	 */
	public DiscoveryConfig setHttpDiscoveryServerConfig(AbstractTCPServerConfig httpDiscoveryServerConfig) {
		this.httpDiscoveryServerConfig = httpDiscoveryServerConfig;
		return this;
	}

	/** {@return the HTTP discovery client configuration} */
	public NetworkClientConfig getHttpDiscoveryClientConfig() {
		return httpDiscoveryClientConfig;
	}

	/**
	 * Sets the HTTP discovery client configuration.
	 *
	 * @param httpDiscoveryClientConfig new HTTP discovery client configuration
	 * @return this discovery configuration
	 */
	public DiscoveryConfig setHttpDiscoveryClientConfig(NetworkClientConfig httpDiscoveryClientConfig) {
		this.httpDiscoveryClientConfig = httpDiscoveryClientConfig;
		return this;
	}
}
