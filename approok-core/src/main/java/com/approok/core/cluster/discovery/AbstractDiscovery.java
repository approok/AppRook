package com.approok.core.cluster.discovery;

import com.approok.core.Context;
import com.approok.core.app.SecurityProfile;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.cluster.Cluster;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.SSLNetworkConfig;
import io.netty.channel.Channel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.NetUtil;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.security.GeneralSecurityException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLPeerUnverifiedException;

/**
 * Provides the shared state and lifecycle for cluster discovery. Extend it to add another
 * discovery transport, and supply the membership operations and consumer registry required by
 * {@link Discovery} .
 */
public abstract class AbstractDiscovery implements Discovery {

	private final Context context;
	private final DiscoveryConfig config;
	private NioEventLoopGroup clientGroup;
	private Future<Void> clientShutdown;

	/** Selects the same canonical cluster member URI used by TCP Discovery before binding. */
	protected static String configuredMemberUri(KeyStoreConfig keys, String clusterId)
			throws GeneralSecurityException, IOException {
		if (clusterId == null || !UUID.fromString(clusterId).toString().equals(clusterId)) {
			throw new SSLPeerUnverifiedException("Discovery requires a canonical cluster UUID");
		}
		return TcpClusterCertificates.member(keys, clusterId);
	}

	/** Reads both member identities only from an established, mutually authenticated TLS session. */
	protected static String authenticatedMemberUri(Channel channel, String clusterId, String localUri)
			throws SSLPeerUnverifiedException {
		var tls = channel == null ? null : channel.pipeline().get(SslHandler.class);
		if (tls == null || !channel.isActive() || !tls.handshakeFuture().isSuccess()) {
			throw new SSLPeerUnverifiedException("Discovery requires an active TLS session");
		}
		var engine = tls.engine();
		if (engine.getUseClientMode()
				? !"HTTPS".equals(engine.getSSLParameters().getEndpointIdentificationAlgorithm())
				: !engine.getNeedClientAuth()) {
			throw new SSLPeerUnverifiedException("Discovery requires peer and endpoint verification");
		}
		var session = engine.getSession();
		String local = TcpClusterCertificates.member(session.getLocalCertificates(), clusterId);
		String peer = TcpClusterCertificates.member(session.getPeerCertificates(), clusterId);
		if (!local.equals(localUri) || peer.equals(local)) {
			throw new SSLPeerUnverifiedException("Discovery member identities do not match the deployment");
		}
		return peer;
	}

	/**
	 * Creates a discovery with the supplied context and configuration.
	 *
	 * @param context context for this operation
	 * @param config settings to use
	 */
	public AbstractDiscovery(Context context, DiscoveryConfig config) {
		this(context, config, true);
	}

	/**
	 * Creates a discovery with an optional initialization hook.
	 *
	 * @param context hosting context
	 * @param config discovery settings
	 * @param initialize whether to call {@link #init()} now. A subclass that defers the hook must call it itself.
	 */
	protected AbstractDiscovery(Context context, DiscoveryConfig config, boolean initialize) {
		this.context = context;
		this.config = config;
		if (initialize) {
			init();
		}
	}

	/** Returns the event loop owned by this discovery instance for outgoing connections. */
	protected synchronized NioEventLoopGroup discoveryClientGroup() {
		if (clientShutdown != null) throw new IllegalStateException("Discovery stopped");
		if (clientGroup == null) clientGroup = new NioEventLoopGroup(1);
		return clientGroup;
	}

	/** Stops outgoing connections and work scheduled on their event loop. */
	protected synchronized Future<Void> stopDiscoveryClients() {
		if (clientShutdown != null) return clientShutdown;
		var stopped = Promise.<Void>promise();
		clientShutdown = stopped.future();
		if (clientGroup == null) stopped.tryComplete();
		else clientGroup.shutdownGracefully(0, 2, TimeUnit.SECONDS).addListener(done -> {
			if (done.isSuccess()) stopped.tryComplete();
			else stopped.tryFail(done.cause());
		});
		return clientShutdown;
	}

	@Override
	public void stop(Handler<AsyncResult<Void>> handler) {
		stopDiscoveryClients().onComplete(handler);
	}

	/** Local identity shared by the Discovery and Node TCP listeners and clients. */
	private record LocalIdentity(String clusterId, String member) {}

	/** Verified identities from the local and peer certificates of one TLS session. */
	protected record TransportIdentity(String localMember, String remoteMember) {}

	private volatile LocalIdentity localIdentity;

	/** Verifies that all cluster transports use the same member URI before binding. */
	protected final String selectIdentity(SSLNetworkConfig... discoveryEndpoints) throws Exception {
		var node = cluster().getCommunicationSpi().getConfig();
		String clusterId = cluster().getClusterConfig().getClusterId();
		String member = endpointIdentity(node.getServerConfig(), clusterId);
		if (!member.equals(endpointIdentity(node.getClientConfig(), clusterId))) {
			throw new SSLPeerUnverifiedException("Node TCP requires the same local client and server identity");
		}
		for (var endpoint : discoveryEndpoints) {
			if (!member.equals(endpointIdentity(endpoint, clusterId))) {
				throw new SSLPeerUnverifiedException("Node TCP and Discovery require the same local member identity");
			}
		}
		localIdentity = new LocalIdentity(clusterId, member);
		return member;
	}

	private static String endpointIdentity(SSLNetworkConfig endpoint, String clusterId) throws Exception {
		var trust = endpoint.getTrustStoreConfig();
		if (trust == null || trust.helper() == null) throw new IllegalArgumentException("Invalid cluster trust store");
		trust.helper().getTrustManagerFactory();
		return TcpClusterCertificates.member(endpoint.getKeyStoreConfig(), clusterId);
	}

	/** Returns whether the deployment explicitly permits local plaintext connections. */
	protected final boolean localDevelopment() {
		return localIdentity == null && getContext() instanceof WiApplication app
				&& SecurityProfile.forDeployment(app) == SecurityProfile.DEVELOPMENT
				&& !cluster().getCommunicationSpi().getConfig().isRequirePeerAuthentication();
	}

	/** Pins localhost to a loopback literal and rejects other names before DNS resolution. */
	protected static String loopbackHost(String host) {
		if ("localhost".equalsIgnoreCase(host)) return "127.0.0.1";
		var address = host == null ? null : NetUtil.createInetAddressFromIpAddressString(host);
		if (address == null || !address.isLoopbackAddress()) {
			throw new IllegalArgumentException("Plaintext cluster connections require a loopback address");
		}
		return address.getHostAddress();
	}

	private static boolean loopback(java.net.SocketAddress address) {
		return address instanceof InetSocketAddress endpoint && !endpoint.isUnresolved()
				&& endpoint.getAddress().isLoopbackAddress();
	}

	/** Returns the authenticated endpoints, or null for a two-ended development loopback. */
	protected final TransportIdentity transportIdentity(Channel socket) throws SSLPeerUnverifiedException {
		var tls = socket.pipeline().get(SslHandler.class);
		if (tls == null) {
			if (localDevelopment() && loopback(socket.localAddress()) && loopback(socket.remoteAddress())) return null;
			throw new SSLPeerUnverifiedException("Cluster plaintext requires two development loopback endpoints");
		}
		var expected = localIdentity;
		if (expected == null || !tls.handshakeFuture().isSuccess()) {
			throw new SSLPeerUnverifiedException("Cluster TLS identity or handshake is missing");
		}
		var session = tls.engine().getSession();
		var local = TcpClusterCertificates.member(session.getLocalCertificates(), expected.clusterId());
		var remote = TcpClusterCertificates.member(session.getPeerCertificates(), expected.clusterId());
		if (!expected.member().equals(local)) throw new SSLPeerUnverifiedException("Cluster local member identity changed");
		if (local.equals(remote)) throw new SSLPeerUnverifiedException("Cluster peer has the local member identity");
		return new TransportIdentity(local, remote);
	}

	/** Checks the transport before the listener accepts a node identifier from a message. */
	public final boolean acceptsNodeSocket(TCPMessageSocket socket) {
		try {
			transportIdentity(socket);
			return true;
		} catch (SSLPeerUnverifiedException | IllegalStateException rejected) {
			return false;
		}
	}

	protected TCPClient discoveryTcpClient(SocketAddress address, NetworkClientConfig settings) {
		if (!settings.isSsl()) {
			if (!localDevelopment() || settings.getProxyConfig() != null) {
				throw new IllegalArgumentException("Cluster connections require mutual TLS");
			}
			address = SocketAddress.inetSocketAddress(address.port(), loopbackHost(address.host()));
		}
		return new TCPClient(context, settings, discoveryClientGroup()).setRemoteAddress(address);
	}

	/** {@return client settings for connecting to the cluster communication listener} */
	protected NetworkClientConfig communicationClientSettings() {
		var communication = cluster().getCommunicationSpi().getConfig();
		boolean authenticate = communication.isRequirePeerAuthentication();
		var base = authenticate ? communication.getClientConfig() : getConfig().getClientConfig();
		var settings = base.withClusterMessagePolicy(authenticate, communication.getAllowedSerializedTypes());
		settings.setReconnectAttempts(0);
		int nodeLimit = communication.getMaxInboundFrameBytes();
		int endpointLimit = communication.getClientConfig().getMaxInboundFrameBytes();
		settings.setMaxInboundFrameBytes(endpointLimit > 0 ? Math.min(nodeLimit, endpointLimit) : nodeLimit);
		if (authenticate) settings.setHostnameVerification(true);
		return settings;
	}

	@Override
	public void createComSocket(SocketAddress comAddress, Handler<AsyncResult<TCPMessageSocket>> handler) {
		var completion = Promise.<TCPMessageSocket>promise();
		completion.onComplete(handler);
		try {
			var settings = communicationClientSettings();
			discoveryTcpClient(comAddress, settings).connect().onComplete(result -> {
				if (result.failed()) {
					completion.tryFail(result.cause());
					return;
				}
				TCPMessageSocket socket = result.result();
				if (!acceptsNodeSocket(socket)) {
					socket.close();
					completion.tryFail(new SSLPeerUnverifiedException("Unverified Node TCP peer"));
					return;
				}
				socket.handler(cluster().getCommunicationSpi().getMessageReceiveHandler()::handle);
				socket.closeFuture().addListener(closed -> cluster().getCommunicationSpi().notifyClientClosed(socket));
				completion.tryComplete(socket);
			});
		} catch (Exception failure) {
			completion.tryFail(failure);
		}
	}

	@Override
	public void processMeshStatus(AbstractInteractMessage message) {
		// no-op by default
	}

	@Override
	public Context getContext() {
		return context;
	}



	/** {@return the cluster} */
	public Cluster cluster() {
		return context.cluster();
	}

	@Override
	public DiscoveryConfig getConfig() {
		return config;
	}


}
