package com.approok.core.socket.tcp;

import com.approok.core.documentation.ChannelSources.Entry;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.documentation.ChannelDocument;
import com.approok.core.socket.AbstractServer;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.nio.NioEventLoopGroup;

/**
 * Accepts framed TCP interaction messages through Netty. Construct with a configured
 * bind address, attach callbacks before listening and check the bind outcome. Call
 * {@link #stop()} when finished. The server shuts down its configured event loop group.
 * {@snippet :
 * import com.approok.core.Context;
 * import com.approok.core.socket.tcp.TCPServer;
 * import com.approok.core.socket.tcp.TCPServerConfig;
 *
 * static TCPServer startServer(Context context, int port) {
 *     var config = new TCPServerConfig().setHost("127.0.0.1").setPort(port);
 *     var server = new TCPServer(context, config);
 *     server.onClientConnected(socket -> socket.handler(message ->
 *             System.out.println(message.getCode())));
 *     server.listen(result -> {
 *         if (result.failed()) context.logger().error(result.cause());
 *     });
 *     return server; // the caller stops it when finished
 * }
 * }
 * @author muharrem ugurelli
 */
public final class TCPServer extends AbstractServer<TCPMessageSocket> {
	/** Runtime role of the traffic accepted by this server. */
	public enum Kind {
		/**
		 * A listener for application TCP messages.
		 */
		APPLICATION,
		/**
		 * A listener for cluster messages.
		 */
		CLUSTER_COMMUNICATION,
		/**
		 * A listener for cluster discovery requests.
		 */
		CLUSTER_DISCOVERY
	}

	private final Kind kind;

	Kind kind() { return kind; }
	private ClusterMessageDecoder clusterMessages;
	private final Set<TCPListenerMetrics> runningListeners = ConcurrentHashMap.newKeySet();

	/**
	 * Pairs a TCP connection handler with the channel documentation registered for it.
	 */
	private record DocumentedHandler(Handler<TCPMessageSocket> handler, Map<String, ChannelDocument> documents)
			implements Handler<TCPMessageSocket> {
		@Override
		public void handle(TCPMessageSocket socket) {
			handler.handle(socket);
		}
	}

	/**
	 * Creates a TCP server with the supplied context, host and port.
	 *
	 * @param context context for this operation
	 * @param host host for this operation
	 * @param port port for this operation
	 */
	public TCPServer(Context context, String host, int port) {
		super(context, host, port);
		setConfig(new TCPServerConfig().setHost(host).setPort(port));
		kind = Kind.APPLICATION;
	}

	/**
	 * Creates a TCP server with the supplied context, host, port and event loop group.
	 *
	 * @param context context for this operation
	 * @param host host for this operation
	 * @param port port for this operation
	 * @param eventLoopGroup event loop group for this operation
	 */
	public TCPServer(Context context, String host, int port, NioEventLoopGroup eventLoopGroup) {
		super(context, host, port, eventLoopGroup);
		setConfig(new TCPServerConfig().setHost(host).setPort(port));
		kind = Kind.APPLICATION;
	}
	
	/**
	 * Creates a server that obtains its address and socket settings from the supplied configuration.
	 * @param context owning runtime context
	 * @param tcpServerConfig configuration containing the host and port
	 */
	public TCPServer(Context context, AbstractTCPServerConfig tcpServerConfig) {
		super(context, tcpServerConfig);
		kind = Kind.APPLICATION;
	}
	
	/**
	 * Creates a configured server that uses a supplied event loop group. Bind failure or
	 * server shutdown can shut down that group.
	 * @param context owning runtime context
	 * @param tcpServerConfig configuration containing the host and port
	 * @param eventLoopGroup group to use for connections and shutdown
	 */
	public TCPServer(Context context, AbstractTCPServerConfig tcpServerConfig, NioEventLoopGroup eventLoopGroup) {
		this(context, tcpServerConfig, eventLoopGroup, Kind.APPLICATION);
	}

	/**
	 * Creates a configured server whose role is reported in listener diagnostics.
	 *
	 * @param context the AppRook runtime context
	 * @param tcpServerConfig the TCP server configuration
	 * @param eventLoopGroup the event loop group that runs network work
	 * @param kind the category of resource or operation
	 */
	public TCPServer(Context context, AbstractTCPServerConfig tcpServerConfig, NioEventLoopGroup eventLoopGroup,
			Kind kind) {
		super(context, tcpServerConfig, eventLoopGroup);
		this.kind = Objects.requireNonNull(kind);
		if (kind == Kind.CLUSTER_COMMUNICATION || kind == Kind.CLUSTER_DISCOVERY) {
			clusterMessages = tcpServerConfig.isSsl() ? new ClusterMessageDecoder(Set.of()) : ClusterMessageDecoder.LOOPBACK;
		}
	}

	/**
	 * Creates a node listener with a fixed type policy before allocating its event loop.
	 * @param context owning context
	 * @param config validated node settings
	 * @param types exact application class names
	 * @return a new unbound listener
	 */
	public static TCPServer clusterCommunication(Context context, TCPServerConfig config, Set<String> types) {
		if (config.isSsl()) checkClusterTls(Kind.CLUSTER_COMMUNICATION, config);
		var decoder = new ClusterMessageDecoder(config.isSsl(), types);
		var server = new TCPServer(context, config, new NioEventLoopGroup(), Kind.CLUSTER_COMMUNICATION);
		server.clusterMessages = decoder;
		return server;
	}

	/**
	 * Enables mutual TLS and restricted deserialization on the cluster communication listener.
	 * Call before {@link #listen(Handler)} with a configured key store and trust store.
	 *
	 * @param allowedSerializedTypes additional trusted class names allowed in messages
	 */
	public void requireClusterPeerAuthentication(Set<String> allowedSerializedTypes) {
		checkClusterTls(kind, getConfig());
		clusterMessages = new ClusterMessageDecoder(allowedSerializedTypes);
	}

	private static void checkClusterTls(Kind kind, AbstractTCPServerConfig config) {
		if (kind != Kind.CLUSTER_COMMUNICATION || !config.isSsl()
				|| config.getClientAuth() != io.netty.handler.ssl.ClientAuth.REQUIRE
				|| config.getKeyStoreConfig() == null || config.getTrustStoreConfig() == null) {
			throw new IllegalArgumentException("Cluster peer authentication requires a cluster TLS server with key and trust stores");
		}
	}

	ClusterMessageDecoder clusterMessages() {
		return clusterMessages;
	}
	
	boolean requiresPeerAuthentication() {
		return clusterMessages != null && clusterMessages.requiresAuthentication();
	}

	/**
	 * Begins an asynchronous bind. Bind failure initiates event loop group shutdown.
	 * @param handler callback for bind success or failure
	 */
	@Override
	public void listen(Handler<AsyncResult<AbstractServer<TCPMessageSocket>>> handler) {
		var listener = new TCPListenerMetrics(kind, getConfig().isSsl(), getAddress(), getConfig());
		getContext().tcpServerDiagnostics().register(listener);
		runningListeners.add(listener);

		Future<Channel> bind;
		try {
			ServerBootstrap bootstrap = new ServerBootstrap();
			getConfig().initSocketWorker(bootstrap, getAddress().isDomainSocket());
			bootstrap.group(mBossGroup, mWorkerGroup).channel(TCPServerSocketChannel.class)
					.childHandler(new TCPServerChannelInitializer(this, getConfig(), listener));
			bind = doBind(bootstrap);
		} catch (RuntimeException | Error failure) {
			finishListener(listener, true);
			throw failure;
		}

		bind.onComplete(result -> {
			if (result.succeeded()) {
				Channel channel = result.result();
				listener.bound(channel.localAddress());
				if (kind == Kind.APPLICATION) {
					String binding = channel.localAddress() instanceof java.net.InetSocketAddress inet
							? Integer.toString(inet.getPort()) : channel.localAddress().toString();
					Runnable unregister = getContext().channelSources().register(() -> listenerDocuments().entrySet()
							.stream().map(entry -> new Entry(
									"tcp", binding, "handler", entry.getKey(), entry.getValue())));
					channel.closeFuture().addListener(closed -> unregister.run());
				}
				channel.closeFuture().addListener(closed -> finishListener(listener, false));
				getContext().logger().info("TCP Server Started -> " + this);
				handler.handle(Future.succeededFuture(this));
			} else {
				finishListener(listener, true);
				mBossGroup.shutdownGracefully();
				mWorkerGroup.shutdownGracefully();
				handler.handle(Future.failedFuture(result.cause()));
			}
		});
	}

	private void finishListener(TCPListenerMetrics listener, boolean bindFailed) {
		listener.end(bindFailed);
		runningListeners.remove(listener);
		getContext().tcpServerDiagnostics().complete(listener);
	}

	@Override
	public void stop() {
		runningListeners.forEach(TCPListenerMetrics::stopping);
		super.stop();
	}

	@Override
	public Handler<TCPMessageSocket> getClientConnected() {
		return super.getClientConnected();
	}

	/**
	 * Registers a connection handler and the contracts for the topics or message codes it dispatches.
	 *
	 * @param documents the channel documentation associated with the handlers
	 * @param handler the callback to invoke for this operation
	 * @return this server
	 */
	public TCPServer onClientConnected(Map<String, ChannelDocument> documents, Handler<TCPMessageSocket> handler) {
		Map<String, ChannelDocument> snapshot = Map.copyOf(documents);
		if (snapshot.keySet().stream().anyMatch(String::isBlank)) {
			throw new IllegalArgumentException("Documented TCP topic or message code must not be blank");
		}
		onClientConnected(new DocumentedHandler(Objects.requireNonNull(handler, "handler"), snapshot));
		return this;
	}

	/** {@return an immutable snapshot of the registered TCP topic or message contracts} */
	public Map<String, ChannelDocument> listenerDocuments() {
		return getClientConnected() instanceof DocumentedHandler handler ? handler.documents() : Map.of();
	}

	@Override
	public TCPServerConfig getConfig() {
		return (TCPServerConfig) super.getConfig();
	}

	@Override
	public String getThreadFactoryPrefix() {
		return getConfig().isSsl() ? "tcp(tls)" : "tcp";
	}

}
