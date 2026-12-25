package com.approok.core.cluster.discovery;

import com.approok.core.Context;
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
import io.netty.channel.Channel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.ssl.SslHandler;

import java.io.IOException;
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

	protected TCPClient discoveryTcpClient(SocketAddress address, NetworkClientConfig settings) {
		return new TCPClient(context, settings, discoveryClientGroup()).setRemoteAddress(address);
	}

	/** {@return client settings for connecting to the cluster communication listener} */
	protected NetworkClientConfig communicationClientSettings() {
		var communication = cluster().getCommunicationSpi().getConfig();
		boolean authenticate = communication.isRequirePeerAuthentication();
		var base = authenticate ? communication.getClientConfig() : getConfig().getClientConfig();
		var settings = base.withClusterMessagePolicy(authenticate, communication.getAllowedSerializedTypes());
		settings.setReconnectAttempts(0);
		settings.setMaxInboundFrameBytes(communication.getMaxInboundFrameBytes());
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
