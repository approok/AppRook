package com.approok.core.tls;

import com.approok.core.buffer.Buffer;
import com.approok.core.socket.NetworkConfig;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPServer;
import io.netty.bootstrap.AbstractBootstrap;
import io.netty.bootstrap.Bootstrap;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.ChannelOption;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.handler.ssl.SslProtocols;

import java.util.*;
import java.util.concurrent.TimeUnit;

/**
 * Network and TLS settings shared by TCP clients and {@link TCPServer servers}.
 * 
 * @author muharrem ugurelli
 *
 */
public abstract class SSLNetworkConfig extends NetworkConfig {

	private static final long serialVersionUID = -1017930581124514494L;

	/**
	 * The default value of TCP-no-delay = true
	 */
	public static final boolean DEFAULT_TCP_NO_DELAY = true;

	/**
	 * The default value of TCP keep alive = false
	 */
	public static final boolean DEFAULT_TCP_KEEP_ALIVE = false;

	/**
	 * The default value of SO_linger = -1
	 */
	public static final int DEFAULT_SO_LINGER = -1;

	/**
	 * SSL enable by default = false
	 */
	public static final boolean DEFAULT_SSL = false;

	/**
	 * Default socket communication timeout = 6000 in milliseconds
	 */
	public static final int DEFAULT_SOCKET_TIMEOUT = 6000;

	/**
	 * Default idle timeout = 0
	 */
	public static final int DEFAULT_IDLE_TIMEOUT = 0;

	/**
	 * Default idle time unit = SECONDS
	 */
	public static final TimeUnit DEFAULT_IDLE_TIMEOUT_TIME_UNIT = TimeUnit.SECONDS;

	/**
	 * Default use alpn = false
	 */
	public static final boolean DEFAULT_USE_ALPN = false;

	/**
	 * The default ENABLED_SECURE_TRANSPORT_PROTOCOLS value = { TLS_v1_2 }
	 */
	public static final Set<String> DEFAULT_ENABLED_SECURE_TRANSPORT_PROTOCOLS = new HashSet<>(Arrays.asList(SslProtocols.TLS_v1_2));

	/**
	 * The default DEFAULT_APPLICATION_PROTECOLS_NAMES value = { "HTTP_2",
	 * "HTTP_1_1" }
	 */
	public static final Set<String> DEFAULT_APPLICATION_PROTECOLS_NAMES = new HashSet<>(Arrays.asList("HTTP_2", "HTTP_1_1"));

	/**
	 * The default TCP_FASTOPEN value = false
	 */
	public static final boolean DEFAULT_TCP_FAST_OPEN = false;

	/**
	 * The default TCP_CORK value = false
	 */
	public static final boolean DEFAULT_TCP_CORK = false;

	/**
	 * The default TCP_QUICKACK value = false
	 */
	public static final boolean DEFAULT_TCP_QUICKACK = false;

	/**
	 * The default value of SSL handshake timeout = 1000
	 */
	public static final long DEFAULT_SSL_HANDSHAKE_TIMEOUT = 2000;

	/**
	 * Default SSL handshake time unit = MILLISECONDS
	 */
	public static final TimeUnit DEFAULT_SSL_HANDSHAKE_TIMEOUT_TIME_UNIT = TimeUnit.MILLISECONDS;

	/** TCP no delay. */
	private boolean tcpNoDelay = DEFAULT_TCP_NO_DELAY;
	/** TCP keep alive. */
	private boolean tcpKeepAlive = DEFAULT_TCP_KEEP_ALIVE;
	/** So linger. */
	private int soLinger = DEFAULT_SO_LINGER;
	/** Idle timeout in milliseconds. */
	private int idleTimeout = DEFAULT_IDLE_TIMEOUT;
	/** Idle timeout unit. */
	private TimeUnit idleTimeoutUnit = DEFAULT_IDLE_TIMEOUT_TIME_UNIT;
	/** Socket timeout in milliseconds. */
	private int socketTimeout = DEFAULT_SOCKET_TIMEOUT;
	/** TLS. */
	private boolean ssl = false;
	/** TLS handshake timeout. */
	private long sslHandshakeTimeout = DEFAULT_SSL_HANDSHAKE_TIMEOUT;
	/** TLS handshake timeout unit. */
	private TimeUnit sslHandshakeTimeoutUnit = DEFAULT_SSL_HANDSHAKE_TIMEOUT_TIME_UNIT;
	/** Enabled cipher suites. */
	private Set<String> enabledCipherSuites;
	/** Crl paths. */
	private ArrayList<String> crlPaths;
	/** Crl values. */
	private ArrayList<Buffer> crlValues;
	/** Use alpn. */
	private boolean useAlpn = DEFAULT_USE_ALPN;
	/** Enabled secure transport protocols. */
	private Set<String> enabledSecureTransportProtocols = DEFAULT_ENABLED_SECURE_TRANSPORT_PROTOCOLS;
	/** Application protocols. */
	private Set<String> applicationProtocols = DEFAULT_APPLICATION_PROTECOLS_NAMES;
	/** TCP fast open. */
	private boolean tcpFastOpen = DEFAULT_TCP_FAST_OPEN;
	/** TCP cork. */
	private boolean tcpCork = DEFAULT_TCP_CORK;
	/** TCP quick ack. */
	private boolean tcpQuickAck = DEFAULT_TCP_QUICKACK;
	/** TLS engine configuration. */
	private SSLEngineConfig sslEngineConfig = SSLEngineConfig.JDK_SSL_ENGINE_CONFIG;

	/** Trust store configuration. */
	private KeyStoreConfig trustStoreConfig;
	/** Key store configuration. */
	private KeyStoreConfig keyStoreConfig;

	/**
	 * Enable standard HTTPS hostname verification (RFC 2818 style) on client SSLEngine.
	 *
	 * Default is false for backward compatibility (older behavior was effectively permissive).
	 */
	private boolean hostnameVerification = false;

	/** Creates a TLS network configuration with its default settings. */
	public SSLNetworkConfig() {
		super();
	}

	/**
	 * Copy constructor
	 *
	 * @param other the options to copy
	 */
	public SSLNetworkConfig(SSLNetworkConfig other) {
		super(other);
		this.tcpNoDelay = other.isTcpNoDelay();
		this.tcpKeepAlive = other.isTcpKeepAlive();
		this.soLinger = other.getSoLinger();
		this.idleTimeout = other.getIdleTimeout();
		this.idleTimeoutUnit = other.getIdleTimeoutUnit() != null ? other.getIdleTimeoutUnit() : DEFAULT_IDLE_TIMEOUT_TIME_UNIT;
		this.ssl = other.isSsl();
		this.sslHandshakeTimeout = other.sslHandshakeTimeout;
		this.sslHandshakeTimeoutUnit = other.getSslHandshakeTimeoutUnit() != null ? other.getSslHandshakeTimeoutUnit() : DEFAULT_SSL_HANDSHAKE_TIMEOUT_TIME_UNIT;
		this.trustStoreConfig = other.getTrustStoreConfig() != null ? other.getTrustStoreConfig().copy() : null;
		this.keyStoreConfig = other.getKeyStoreConfig() != null ? other.getKeyStoreConfig().copy() : null;
		this.enabledCipherSuites = other.getEnabledCipherSuites() == null ? new LinkedHashSet<>() : new LinkedHashSet<>(other.getEnabledCipherSuites());
		this.crlPaths = other.getCrlPaths() == null ? new ArrayList<>() : new ArrayList<>(other.getCrlPaths());
		this.crlValues = other.getCrlValues() == null ? new ArrayList<>() : new ArrayList<>(other.getCrlValues());
		this.useAlpn = other.useAlpn;
		this.sslEngineConfig = other.sslEngineConfig != null ? other.sslEngineConfig : null;
		this.enabledSecureTransportProtocols = other.getEnabledSecureTransportProtocols() == null ? new LinkedHashSet<>()
				: new LinkedHashSet<>(other.getEnabledSecureTransportProtocols());
		this.tcpFastOpen = other.isTcpFastOpen();
		this.tcpCork = other.isTcpCork();
		this.tcpQuickAck = other.isTcpQuickAck();
		this.hostnameVerification = other.isHostnameVerification();
	}

	/**
	 * Initialize the worker {@link Bootstrap} with this config
	 *
	 * @param bootstrap the Netty bootstrap to configure
	 * @param domainSocket whether domain socket is enabled
	 */
	public void initSocketWorker(AbstractBootstrap<?, ?> bootstrap, boolean domainSocket) {

		if (this instanceof NetworkClientConfig) {
			if (!domainSocket) {
				bootstrap.option(ChannelOption.SO_REUSEADDR, isReuseAddress());
				bootstrap.option(ChannelOption.TCP_NODELAY, isTcpNoDelay());
				bootstrap.option(ChannelOption.SO_KEEPALIVE, isTcpKeepAlive());
			}
			if (getSendBufferSize() != -1) {
				bootstrap.option(ChannelOption.SO_SNDBUF, getSendBufferSize());
			}
		}
		bootstrap.option(ChannelOption.SO_REUSEADDR, isReuseAddress());

		if (getReceiveBufferSize() != -1) {
			bootstrap.option(ChannelOption.SO_RCVBUF, getReceiveBufferSize());
			bootstrap.option(ChannelOption.RCVBUF_ALLOCATOR, new FixedRecvByteBufAllocator(getReceiveBufferSize()));
		}
		if (getSoLinger() != -1) {
			bootstrap.option(ChannelOption.SO_LINGER, getSoLinger());
		}
		if (getTrafficClass() != -1) {
			bootstrap.option(ChannelOption.IP_TOS, getTrafficClass());
		}

		bootstrap.option(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT);

	}

	/**
	 * Tests whether TCP no delay is set.
	 *
	 * @return TCP no delay is enabled
	 */
	public boolean isTcpNoDelay() {
		return tcpNoDelay;
	}

	/**
	 * Set whether TCP no delay is enabled
	 *
	 * @param tcpNoDelay true if TCP no delay is enabled
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setTcpNoDelay(boolean tcpNoDelay) {
		this.tcpNoDelay = tcpNoDelay;
		return this;
	}

	/**
	 * Tests whether TCP keep alive is set.
	 *
	 * @return is TCP keep alive enabled?
	 */
	public boolean isTcpKeepAlive() {
		return tcpKeepAlive;
	}

	/**
	 * Set whether TCP keep alive is enabled
	 *
	 * @param tcpKeepAlive true if TCP keep alive is enabled
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setTcpKeepAlive(boolean tcpKeepAlive) {
		this.tcpKeepAlive = tcpKeepAlive;
		return this;
	}

	/**
	 * Returns the so linger.
	 *
	 *
	 * @return is SO_linger enabled
	 */
	public int getSoLinger() {
		return soLinger;
	}

	/**
	 * Set whether SO_linger keep alive is enabled
	 *
	 * @param soLinger true if SO_linger is enabled
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setSoLinger(int soLinger) {
		if (soLinger < 0 && soLinger != DEFAULT_SO_LINGER) {
			throw new IllegalArgumentException("soLinger must be >= 0");
		}
		this.soLinger = soLinger;
		return this;
	}

	/**
	 * Set the idle timeout, default time unit is seconds. Zero means don't timeout.
	 * This determines if a connection will timeout and be closed if no data is
	 * received within the timeout.
	 *
	 * If you want change default time unit, use
	 * {@link #setIdleTimeoutUnit(TimeUnit)}
	 *
	 * @param idleTimeout the timeout, in seconds
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setIdleTimeout(int idleTimeout) {
		if (idleTimeout < 0) {
			throw new IllegalArgumentException("idleTimeout must be >= 0");
		}
		this.idleTimeout = idleTimeout;
		return this;
	}

	/**
	 * Returns the idle timeout in milliseconds.
	 *
	 * @return the idle timeout, in time unit specified by
	 *         {@link #getIdleTimeoutUnit()}.
	 */
	public int getIdleTimeout() {
		return idleTimeout;
	}

	/**
	 * Set the idle timeout unit. If not specified, default is seconds.
	 *
	 * @param idleTimeoutUnit specify time unit.
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setIdleTimeoutUnit(TimeUnit idleTimeoutUnit) {
		this.idleTimeoutUnit = idleTimeoutUnit;
		return this;
	}

	/**
	 * Returns the idle timeout unit.
	 *
	 * @return the idle timeout unit.
	 */
	public TimeUnit getIdleTimeoutUnit() {
		return idleTimeoutUnit;
	}

	/**
	 * Tests whether TLS is set.
	 *
	 *
	 * @return is SSL/TLS enabled?
	 */
	public boolean isSsl() {
		return ssl;
	}

	/**
	 * Set whether SSL/TLS is enabled
	 *
	 * @param ssl true if enabled
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setSsl(boolean ssl) {
		this.ssl = ssl;
		return this;
	}

	/**
	 * Add an enabled cipher suite, appended to the ordered suites.
	 *
	 * @param suite the suite
	 * @return for fluently coding
	 */
	public SSLNetworkConfig addEnabledCipherSuite(String suite) {
		enabledCipherSuites.add(suite);
		return this;
	}

	/**
	 * Returns the enabled cipher suites.
	 *
	 *
	 * @return the enabled cipher suites
	 */
	public Set<String> getEnabledCipherSuites() {
		return enabledCipherSuites;
	}

	/**
	 * Returns the crl paths.
	 *
	 *
	 * @return the CRL (Certificate revocation list) paths
	 */
	public List<String> getCrlPaths() {
		return crlPaths;
	}

	/**
	 * Add a CRL path
	 *
	 * @param crlPath the path
	 * @return for fluently coding
	 * @throws NullPointerException a required reference is {@code null}
	 */
	public SSLNetworkConfig addCrlPath(String crlPath) throws NullPointerException {
		Objects.requireNonNull(crlPath, "No null crl accepted");
		crlPaths.add(crlPath);
		return this;
	}

	/**
	 * Get the CRL values
	 *
	 * @return the list of values
	 */
	public List<Buffer> getCrlValues() {
		return crlValues;
	}

	/**
	 * Add a CRL value
	 *
	 * @param crlValue the value
	 * @return for fluently coding
	 * @throws NullPointerException a required reference is {@code null}
	 */
	public SSLNetworkConfig addCrlValue(Buffer crlValue) throws NullPointerException {
		Objects.requireNonNull(crlValue, "No null crl accepted");
		crlValues.add(crlValue);
		return this;
	}

	/**
	 * Tests whether use alpn is set.
	 *
	 * @return whether to use or not Application-Layer Protocol Negotiation
	 */
	public boolean isUseAlpn() {
		return useAlpn;
	}

	/**
	 * Set the ALPN usage.
	 *
	 * @param useAlpn true when Application-Layer Protocol Negotiation should be
	 *                used
	 * @return this TLS network configuration
	 */
	public SSLNetworkConfig setUseAlpn(boolean useAlpn) {
		this.useAlpn = useAlpn;
		return this;
	}

	/**
	 * Sets the list of enabled SSL/TLS protocols.
	 *
	 * @param enabledSecureTransportProtocols the SSL/TLS protocols to enable
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setEnabledSecureTransportProtocols(Set<String> enabledSecureTransportProtocols) {
		this.enabledSecureTransportProtocols = enabledSecureTransportProtocols;
		return this;
	}

	/**
	 * Add an enabled SSL/TLS protocols, appended to the ordered protocols.
	 *
	 * @param protocol the SSL/TLS protocol to enable
	 * @return for fluently coding
	 */
	public SSLNetworkConfig addEnabledSecureTransportProtocol(String protocol) {
		enabledSecureTransportProtocols.add(protocol);
		return this;
	}

	/**
	 * Removes an enabled SSL/TLS protocol from the ordered protocols.
	 *
	 * @param protocol the SSL/TLS protocol to disable
	 * @return for fluently coding
	 */
	public SSLNetworkConfig removeEnabledSecureTransportProtocol(String protocol) {
		enabledSecureTransportProtocols.remove(protocol);
		return this;
	}

	/**
	 * Tests whether TCP fast open is set.
	 *
	 * @return wether {@code TCP_FASTOPEN} option is enabled
	 */
	public boolean isTcpFastOpen() {
		return tcpFastOpen;
	}

	/**
	 * Enable the {@code TCP_FASTOPEN} option - only with linux native transport.
	 *
	 * @param tcpFastOpen the fast open value
	 * @return this TLS network configuration
	 */
	public SSLNetworkConfig setTcpFastOpen(boolean tcpFastOpen) {
		this.tcpFastOpen = tcpFastOpen;
		return this;
	}

	/**
	 * Tests whether TCP cork is set.
	 *
	 * @return wether {@code TCP_CORK} option is enabled
	 */
	public boolean isTcpCork() {
		return tcpCork;
	}

	/**
	 * Enable the {@code TCP_CORK} option - only with linux native transport.
	 *
	 * @param tcpCork the cork value
	 * @return this TLS network configuration
	 */
	public SSLNetworkConfig setTcpCork(boolean tcpCork) {
		this.tcpCork = tcpCork;
		return this;
	}

	/**
	 * Tests whether TCP quick ack is set.
	 *
	 * @return wether {@code TCP_QUICKACK} option is enabled
	 */
	public boolean isTcpQuickAck() {
		return tcpQuickAck;
	}

	/**
	 * Enable the {@code TCP_QUICKACK} option - only with linux native transport.
	 *
	 * @param tcpQuickAck the quick ack value
	 * @return this TLS network configuration
	 */
	public SSLNetworkConfig setTcpQuickAck(boolean tcpQuickAck) {
		this.tcpQuickAck = tcpQuickAck;
		return this;
	}

	/**
	 * Returns the enabled SSL/TLS protocols
	 * 
	 * @return the enabled protocols
	 */
	public Set<String> getEnabledSecureTransportProtocols() {
		return new LinkedHashSet<>(enabledSecureTransportProtocols);
	}

	/**
	 * Returns the TLS handshake timeout.
	 *
	 * @return the SSL handshake timeout, in time unit specified by
	 *         {@link #getSslHandshakeTimeoutUnit()}.
	 */
	public long getSslHandshakeTimeout() {
		return sslHandshakeTimeout;
	}

	/**
	 * Set the SSL handshake timeout, default time unit is seconds.
	 *
	 * @param sslHandshakeTimeout the SSL handshake timeout to set, in milliseconds
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setSslHandshakeTimeout(long sslHandshakeTimeout) {
		if (sslHandshakeTimeout < 0) {
			throw new IllegalArgumentException("sslHandshakeTimeout must be >= 0");
		}
		this.sslHandshakeTimeout = sslHandshakeTimeout;
		return this;
	}

	/**
	 * Set the SSL handshake timeout unit. If not specified, default is seconds.
	 *
	 * @param sslHandshakeTimeoutUnit specify time unit.
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setSslHandshakeTimeoutUnit(TimeUnit sslHandshakeTimeoutUnit) {
		this.sslHandshakeTimeoutUnit = sslHandshakeTimeoutUnit;
		return this;
	}

	/**
	 * Returns the TLS handshake timeout unit.
	 *
	 * @return the SSL handshake timeout unit.
	 */
	public TimeUnit getSslHandshakeTimeoutUnit() {
		return sslHandshakeTimeoutUnit;
	}

	/**
	 * Get the {@link KeyStoreConfig}
	 *
	 * @return the key store configuration
	 */
	public KeyStoreConfig getKeyStoreConfig() {
		return keyStoreConfig;
	}

	/**
	 * Set the {@link KeyStoreConfig} for TCP Server
	 *
	 * @param keyStoreConfig new key store configuration
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setKeyStoreConfig(KeyStoreConfig keyStoreConfig) {
		this.keyStoreConfig = keyStoreConfig;
		return this;
	}

	/**
	 * Returns the application protocols.
	 *
	 *
	 * @return the application protocols
	 */
	public Set<String> getApplicationProtocols() {
		return applicationProtocols;
	}

	/**
	 * Sets the application protocols.
	 *
	 * @param applicationProtocols new application protocols
	 * @return this TLS network configuration
	 */
	public SSLNetworkConfig setApplicationProtocols(Set<String> applicationProtocols) {
		this.applicationProtocols = applicationProtocols;
		return this;
	}

	/** {@return the TLS engine configuration} */
	public SSLEngineConfig getSslEngineConfig() {
		return sslEngineConfig;
	}

	/**
	 * Sets the TLS engine configuration.
	 *
	 * @param sslEngineConfig new TLS engine configuration
	 * @return this TLS network configuration
	 */
	public SSLNetworkConfig setSslEngineConfig(SSLEngineConfig sslEngineConfig) {
		this.sslEngineConfig = sslEngineConfig;
		return this;
	}

	/**
	 * Get the Trust Store Config for client trusted certificates
	 * 
	 * @return {@link KeyStoreConfig}
	 */
	public KeyStoreConfig getTrustStoreConfig() {
		return trustStoreConfig;
	}

	/**
	 * Set the Trust Store Config for client trusted certificates
	 *
	 * @param trustStoreConfig new trust store configuration
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setTrustStoreConfig(KeyStoreConfig trustStoreConfig) {
		this.trustStoreConfig = trustStoreConfig;
		return this;
	}

	/**
	 * Get the socket timeout in milliseconds
	 *
	 * @return the socket timeout in milliseconds
	 */
	public int getSocketTimeout() {
		return socketTimeout;
	}

	/**
	 * Set the socket timeout in milliseconds
	 *
	 * @param socketTimeout socket timeout in milliseconds
	 */
	public void setSocketTimeout(int socketTimeout) {
		this.socketTimeout = socketTimeout;
	}

	/**
	 * Tests whether hostname verification is set.
	 *
	 * @return wether hostname verification is enabled
	 */
	public boolean isHostnameVerification() {
		return hostnameVerification;
	}

	/**
	 * Enable standard HTTPS hostname verification (RFC 2818 style) on client SSLEngine.
	 *
	 * Default is false for backward compatibility (older behavior was effectively permissive).
	 *
	 * @param hostnameVerification true to enable hostname verification
	 * @return for fluently coding
	 */
	public SSLNetworkConfig setHostnameVerification(boolean hostnameVerification) {
		this.hostnameVerification = hostnameVerification;
		return this;
	}

}
