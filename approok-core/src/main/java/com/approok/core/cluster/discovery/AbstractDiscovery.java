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
import io.netty.channel.nio.NioEventLoopGroup;

import java.util.concurrent.TimeUnit;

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