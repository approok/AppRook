package com.approok.core.socket.tcp;

import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.SSLEngineConfig;
import com.approok.core.tls.SSLNetworkConfig;
import com.approok.core.socket.NetworkConfig;
import io.netty.bootstrap.AbstractBootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.PooledByteBufAllocator;
import io.netty.channel.ChannelOption;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.handler.ssl.ClientAuth;

import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Shared network and TLS settings for TCP servers. */
public abstract class AbstractTCPServerConfig extends SSLNetworkConfig {

	private static final long serialVersionUID = 951808635742252600L;

	/**
	 * The default host to listen
	 */
	public static final String DEFAULT_HOST = "0.0.0.0";

	/** Default port to listen (value is {@code 43300}). */
	public static final int DEFAULT_PORT = 43300;

	/**
	 * The default accept backlog = 1024
	 */
	public static final int DEFAULT_ACCEPT_BACKLOG = -1;

	/**
	 * Default value of whether {@link ClientAuth} is required
	 * <p>
	 * if the ClientAuth is {@link ClientAuth#REQUIRE},it must initialize the ssl
	 * configuration of clients that will connect to the server
	 */
	public static final ClientAuth DEFAULT_CLIENT_AUTH = ClientAuth.REQUIRE;

	/**
	 * Default value of whether the server supports SNI = false
	 */
	public static final boolean DEFAULT_SNI = false;

	/**
	 * Default worker thread count for server EventLoopGroup. -1 means "use Netty
	 * default"
	 */
	public static final int DEFAULT_WORKER_THREADS = -1;

	/** Port. */
	private int port = DEFAULT_PORT;
	/** Host. */
	private String host = DEFAULT_HOST;
	/** Accept backlog. */
	private int acceptBacklog = DEFAULT_ACCEPT_BACKLOG;
	/** Client auth. */
	private ClientAuth clientAuth = DEFAULT_CLIENT_AUTH;
	/** Sni. */
	private boolean sni = DEFAULT_SNI;
	/** Worker threads. */
	private int workerThreads = DEFAULT_WORKER_THREADS;

	/** Creates a TCP server configuration with its default settings. */
	public AbstractTCPServerConfig() {

	}

	/**
	 * Creates a TCP server configuration from the supplied instance.
	 *
	 * @param other source instance
	 */
	public AbstractTCPServerConfig(SSLNetworkConfig other) {
		super(other);
	}

	@Override
	public void initSocketWorker(AbstractBootstrap<?, ?> bootstrap, boolean domainSocket) {
		super.initSocketWorker(bootstrap, domainSocket);

		ServerBootstrap serverBootstrap = (ServerBootstrap) bootstrap;

		if (!domainSocket) {
			serverBootstrap.childOption(ChannelOption.SO_KEEPALIVE, isTcpKeepAlive());
			serverBootstrap.childOption(ChannelOption.TCP_NODELAY, isTcpNoDelay());
		}
		if (getSendBufferSize() != -1) {
			serverBootstrap.childOption(ChannelOption.SO_SNDBUF, getSendBufferSize());
		}

		if (getReceiveBufferSize() != -1) {
			serverBootstrap.childOption(ChannelOption.SO_RCVBUF, getReceiveBufferSize());
			serverBootstrap.childOption(ChannelOption.RCVBUF_ALLOCATOR,
					new FixedRecvByteBufAllocator(getReceiveBufferSize()));
		}
		if (getSoLinger() != -1) {
			serverBootstrap.childOption(ChannelOption.SO_LINGER, getSoLinger());
		}
		if (getTrafficClass() != -1) {
			serverBootstrap.childOption(ChannelOption.IP_TOS, getTrafficClass());
		}
		serverBootstrap.childOption(ChannelOption.ALLOCATOR, PooledByteBufAllocator.DEFAULT);
		if (getAcceptBacklog() != -1) {
			serverBootstrap.option(ChannelOption.SO_BACKLOG, getAcceptBacklog());
		}

	}

	/**
	 * Get the binding port
	 *
	 * @return the port
	 */
	public int getPort() {
		return port;
	}

	/**
	 * Set the server port
	 *
	 * @param port new port
	 * @return for fluently coding
	 */
	public AbstractTCPServerConfig setPort(int port) {
		this.port = port;
		return this;
	}

	/** {@return the host} */
	public String getHost() {
		return host;
	}

	/**
	 * Set the server host
	 *
	 * @param host new host
	 * @return for fluently coding
	 */
	public AbstractTCPServerConfig setHost(String host) {
		this.host = host;
		return this;
	}

	/**
	 * Get the accept back log
	 *
	 * @return the accept backlog
	 */
	public int getAcceptBacklog() {
		return acceptBacklog;
	}

	/**
	 * Set the accept back log
	 *
	 * @param acceptBacklog accept backlog
	 * @return for fluently coding
	 */
	public AbstractTCPServerConfig setAcceptBacklog(int acceptBacklog) {
		this.acceptBacklog = acceptBacklog;
		return this;
	}

	/**
	 * Get the {@link ClientAuth}
	 *
	 * @return the client auth
	 */
	public ClientAuth getClientAuth() {
		return clientAuth;
	}

	/**
	 * Set the {@link ClientAuth}
	 *
	 * @param clientAuth One of "NONE, OPTIONAL, REQUIRED"
	 *                   <ul>
	 *                   <li>NONE: Indicates that the
	 *                   {@link javax.net.ssl.SSLEngine} will not request client
	 *                   authentication.</li>
	 *                   <li>OPTIONAL: Indicates that the
	 *                   {@link javax.net.ssl.SSLEngine} will request client
	 *                   authentication.</li>
	 *                   <li>REQUIRE: Indicates that the
	 *                   {@link javax.net.ssl.SSLEngine} will *require* client
	 *                   authentication.</li>
	 *                   </ul>
	 * @return for fluently coding
	 */
	public AbstractTCPServerConfig setClientAuth(ClientAuth clientAuth) {
		this.clientAuth = clientAuth;
		return this;
	}

	/**
	 * Get the server supports Server Name Indiciation
	 *
	 * @return whether sni is set
	 */
	public boolean isSni() {
		return sni;
	}

	/**
	 * Set the server supports Server Name Indiciation
	 *
	 * @param sni new sni
	 * @return for fluently coding
	 */
	public AbstractTCPServerConfig setSni(boolean sni) {
		this.sni = sni;
		return this;
	}

	@Override
	public AbstractTCPServerConfig setApplicationProtocols(Set<String> applicationProtocols) {
		return (AbstractTCPServerConfig) (AbstractTCPServerConfig) super.setApplicationProtocols(applicationProtocols);
	}

	@Override
	public AbstractTCPServerConfig setIdleTimeout(int idleTimeout) {
		return (AbstractTCPServerConfig) (AbstractTCPServerConfig) super.setIdleTimeout(idleTimeout);
	}

	@Override
	public AbstractTCPServerConfig setKeyStoreConfig(KeyStoreConfig keyStoreConfig) {
		return (AbstractTCPServerConfig) super.setKeyStoreConfig(keyStoreConfig);
	}

	@Override
	public AbstractTCPServerConfig setReceiveBufferSize(int receiveBufferSize) {
		return (AbstractTCPServerConfig) super.setReceiveBufferSize(receiveBufferSize);
	}

	@Override
	public AbstractTCPServerConfig setReusePort(boolean reusePort) {
		return (AbstractTCPServerConfig) super.setReusePort(reusePort);
	}

	@Override
	public AbstractTCPServerConfig setSendBufferSize(int sendBufferSize) {
		return (AbstractTCPServerConfig) super.setSendBufferSize(sendBufferSize);
	}

	@Override
	public AbstractTCPServerConfig setEnabledSecureTransportProtocols(Set<String> enabledSecureTransportProtocols) {
		return (AbstractTCPServerConfig) super.setEnabledSecureTransportProtocols(enabledSecureTransportProtocols);
	}

	@Override
	public AbstractTCPServerConfig setIdleTimeoutUnit(TimeUnit idleTimeoutUnit) {
		return (AbstractTCPServerConfig) super.setIdleTimeoutUnit(idleTimeoutUnit);
	}

	@Override
	public NetworkConfig setLogActivity(boolean logActivity) {
		return (AbstractTCPServerConfig) super.setLogActivity(logActivity);
	}

	@Override
	public NetworkConfig setReuseAddress(boolean reuseAddress) {
		return (AbstractTCPServerConfig) super.setReuseAddress(reuseAddress);
	}

	@Override
	public AbstractTCPServerConfig setSoLinger(int soLinger) {

		return (AbstractTCPServerConfig) super.setSoLinger(soLinger);
	}

	@Override
	public AbstractTCPServerConfig setSsl(boolean ssl) {
		return (AbstractTCPServerConfig) super.setSsl(ssl);
	}

	@Override
	public AbstractTCPServerConfig setSslHandshakeTimeout(long sslHandshakeTimeout) {
		return (AbstractTCPServerConfig) super.setSslHandshakeTimeout(sslHandshakeTimeout);
	}

	@Override
	public AbstractTCPServerConfig setSslEngineConfig(SSLEngineConfig sslEngineConfig) {
		return (AbstractTCPServerConfig) super.setSslEngineConfig(sslEngineConfig);
	}

	@Override
	public AbstractTCPServerConfig setSslHandshakeTimeoutUnit(TimeUnit sslHandshakeTimeoutUnit) {
		return (AbstractTCPServerConfig) super.setSslHandshakeTimeoutUnit(sslHandshakeTimeoutUnit);
	}

	@Override
	public AbstractTCPServerConfig setTcpCork(boolean tcpCork) {
		return (AbstractTCPServerConfig) super.setTcpCork(tcpCork);
	}

	@Override
	public AbstractTCPServerConfig setTcpFastOpen(boolean tcpFastOpen) {

		return (AbstractTCPServerConfig) super.setTcpFastOpen(tcpFastOpen);
	}

	@Override
	public AbstractTCPServerConfig setTcpKeepAlive(boolean tcpKeepAlive) {
		return (AbstractTCPServerConfig) super.setTcpKeepAlive(tcpKeepAlive);
	}

	@Override
	public AbstractTCPServerConfig setTcpNoDelay(boolean tcpNoDelay) {
		return (AbstractTCPServerConfig) super.setTcpNoDelay(tcpNoDelay);
	}

	@Override
	public AbstractTCPServerConfig setTcpQuickAck(boolean tcpQuickAck) {
		return (AbstractTCPServerConfig) super.setTcpQuickAck(tcpQuickAck);
	}

	@Override
	public NetworkConfig setTrafficClass(int trafficClass) {
		return (AbstractTCPServerConfig) super.setTrafficClass(trafficClass);
	}

	@Override
	public AbstractTCPServerConfig setTrustStoreConfig(KeyStoreConfig trustStoreConfig) {
		return (AbstractTCPServerConfig) super.setTrustStoreConfig(trustStoreConfig);
	}

	@Override
	public AbstractTCPServerConfig setUseAlpn(boolean useAlpn) {
		return (AbstractTCPServerConfig) super.setUseAlpn(useAlpn);
	}

	/** {@return the worker threads} */
	public int getWorkerThreads() {
		return workerThreads;
	}

	/**
	 * Sets the worker threads.
	 *
	 * @param workerThreads new worker threads
	 * @return this TCP server configuration
	 */
	public AbstractTCPServerConfig setWorkerThreads(int workerThreads) {
		if (workerThreads == 0 || workerThreads < -1) {
			throw new IllegalArgumentException("workerThreads must be -1 or > 0");
		}
		this.workerThreads = workerThreads;
		return this;
	}

}
