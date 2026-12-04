package com.approok.core.socket.tcp;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.tls.SSLContextHelper;
import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.SocketAddress;
import com.approok.core.type.SocketConnectionState;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.SocketChannel;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslHandler;

import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLParameters;
import java.util.Objects;

/**
 * Connects a typed AppRook socket to a remote endpoint over Netty, with optional TLS. Extend it to
 * supply the socket and channel setup for your protocol. A connect result arrives through the
 * callback. Close the client when finished, and shut down an event loop group you supplied
 * yourself.
 *
 * @param <T> the socket used by the client
 * @param <E> the message type carried on the socket
 */
public abstract class AbstractNetworkClient<T extends AbstractNetworkSocket<E>, E> implements NetworkClient<T, E> {

  private Handler<Void> connectionClosed;
  private Handler<T> connected;
  private Handler<Throwable> exceptionCaught;

  private Context context;

  /** Event loop group. */
  protected EventLoopGroup eventLoopGroup;
  /** Bootstrap. */
  protected Bootstrap mBootstrap;

  private volatile SocketAddress remoteAddress;
  private SocketChannel channel;

  private SslContext sslContext;
  private NetworkClientConfig config;
  /** TLS context helper. */
  protected SSLContextHelper mSslContextHelper;

  private SocketConnectionState connectionState = SocketConnectionState.CREATED;

  /**
   * True if this client created the EventLoopGroup internally.
   * If EventLoopGroup is injected from outside, we must NOT shut it down in close().
   */
  private volatile boolean ownsEventLoopGroup = true;

  /**
   * Creates a network client with the supplied context and configuration.
   *
   * @param context context for this operation
   * @param config settings to use
   */
  public AbstractNetworkClient(Context context, NetworkClientConfig config) {
    this.setContext(context);
    this.setConfig(config);
    mSslContextHelper = SSLContextHelper.create(getConfig());
    if (getConfig().isSsl()) {
      setSslContext(mSslContextHelper.forClient());
    }
  }

  /**
   * Creates a network client with the supplied context, configuration, host and port.
   *
   * @param context context for this operation
   * @param config settings to use
   * @param host host for this operation
   * @param port port for this operation
   */
  public AbstractNetworkClient(Context context, NetworkClientConfig config, String host, int port) {
    this.setContext(context);
    this.setConfig(config);
    mSslContextHelper = SSLContextHelper.create(getConfig());
    this.remoteAddress = SocketAddress.inetSocketAddress(port, host);
    if (getConfig().isSsl()) {
      setSslContext(mSslContextHelper.forClient(host, port));
    }
  }

  /**
   * Creates a network client with the supplied context, configuration and event loop group.
   *
   * @param context context for this operation
   * @param config settings to use
   * @param eventLoopGroup event loop group for this operation
   */
  public AbstractNetworkClient(Context context, NetworkClientConfig config, EventLoopGroup eventLoopGroup) {
    this.setContext(context);
    this.setConfig(config);
    this.eventLoopGroup = eventLoopGroup;
    this.ownsEventLoopGroup = false; 
    mSslContextHelper = SSLContextHelper.create(getConfig());
    if (getConfig().isSsl() && sslContext == null) {
      setSslContext(mSslContextHelper.forClient());
    }
  }

  /**
   * Initializes SSL handler for a channel pipeline.
   *
   * Summary (EN):
   * - Adds an SslHandler to the pipeline based on whether a trust store is configured.
   * - When a trust store is not provided, falls back to a trust-all SSL context (legacy behavior).
   * - Uses the current remoteAddress host/port for SNI and engine creation.
   *
   * @param channel channel for this operation
   * @param pipeline pipeline for this operation
   */
  public void initSslHandler(AbstractNetworkSocket<?> channel, ChannelPipeline pipeline) {

    if (getConfig().getTrustStoreConfig() != null) {
      SSLEngine engine = getSslContext().newEngine(
        channel.alloc(),
        getRemoteAddress().host(),
        getRemoteAddress().port()
      );
      engine.setUseClientMode(true);

      try {
        SSLParameters params = engine.getSSLParameters();
        if (getConfig().isHostnameVerification()) {
          params.setEndpointIdentificationAlgorithm("HTTPS");
        } else {
          // Best-effort disable. Some Netty/JDK runtimes still keep HTTPS by default.
          params.setEndpointIdentificationAlgorithm("");
        }
        engine.setSSLParameters(params);
      } catch (Exception ignore) {
      }

      // Client auth settings are only meaningful for mutual TLS; don't force them by default.
      // ...existing code...

      SslHandler sslHandler = new SslHandler(engine);
      pipeline.addLast("sslHandler", sslHandler);
    } else {
      SslContext sslContext = SSLContextHelper.forClientTrustAll();
      SSLEngine engine = sslContext.newEngine(
        channel.alloc(),
        getRemoteAddress().host(),
        getRemoteAddress().port()
      );
      engine.setUseClientMode(true);

      try {
        SSLParameters params = engine.getSSLParameters();
        if (getConfig().isHostnameVerification()) {
          params.setEndpointIdentificationAlgorithm("HTTPS");
        } else {
          params.setEndpointIdentificationAlgorithm("");
        }
        engine.setSSLParameters(params);
      } catch (Exception ignore) {
      }

      pipeline.addLast("sslHandler", new SslHandler(engine));
    }
  }

  /**
   * Starts an asynchronous connection attempt to the configured remote address.
   * @return future for the typed connection or its failure
   * @throws NullPointerException if the remote address was never configured
   */
  public Future<T> connect() {
    Objects.requireNonNull(remoteAddress, "The remote address must be initialized");
    Promise<T> promise = Promise.promise();
    initConnect(promise);
    return promise.future();
  }

  /**
   * Stores the remote host and port and initiates an asynchronous connection.
   * @param host remote hostname or IP address
   * @param port TCP port
   * @return future for the typed connection or its failure
   */
  public Future<T> connect(String host, int port) {
    this.remoteAddress = SocketAddress.inetSocketAddress(port, host);
    return connect();
  }

  /**
   * Stores the remote address and initiates an asynchronous connection.
   * @param remoteAddress destination
   * @return future for the typed connection or its failure
   */
  public Future<T> connect(SocketAddress remoteAddress) {
    this.remoteAddress = remoteAddress;
    return connect();
  }

  /**
   * Initializes the bootstrap and kicks off the connection attempt.
   *
   * Summary (EN):
   * - Creates a new Bootstrap per connect attempt to avoid cross-request races (handler not set, remoteAddress races).
   * - Ensures EventLoopGroup exists (creates one if not injected).
   * - Starts async connect and completes connectHandler accordingly.
   *
   * @param connectHandler connect handler for this operation
   */
  public void initConnect(Promise<T> connectHandler) {

    Bootstrap bootstrap = new Bootstrap();

    if (eventLoopGroup == null) {
      eventLoopGroup = new NioEventLoopGroup(getConfig().getEventLoopGroupThreads());
      ownsEventLoopGroup = true; // internally-managed
    }

    bootstrap
      .group(eventLoopGroup)
      .channel(getSocketClass())
      .handler(getChannelInitializer(connectHandler));

    // Apply all socket options from config (SO_REUSEADDR, TCP_NODELAY, CONNECT_TIMEOUT_MILLIS, etc.)
    // This was missing and caused "Address already in use" under high load because
    // CONNECT_TIMEOUT_MILLIS was never set on the bootstrap, and SO_REUSEADDR was not applied,
    // causing TIME_WAIT sockets to exhaust the ephemeral port range on Windows.
    getConfig().initSocketWorker(bootstrap, false);

    // Keep the field for compatibility/diagnostics (some code might read it),
    // but we don't rely on it for correctness.
    this.mBootstrap = bootstrap;

    doConnect(bootstrap, remoteAddress, getConfig().getReconnectAttempts())
      // channelActive can report the same connection before this callback.
      .onSuccess(connectHandler::tryComplete)
      .onFailure(connectHandler::tryFail);
  }

  /**
   * Performs the actual async connect attempt.
   *
   * Summary (EN):
   * - Uses Netty listeners instead of blocking sync().
   * - Maintains legacy state transitions and reconnect cycle behavior hooks.
   * - Avoids shutting down externally-provided EventLoopGroups on failure.
   *
   * @param bootstrap bootstrap for this operation
   * @param address address for this operation
   * @param remainingConnectAttempts remaining connect attempts for this operation
   * @return future for the t result
   */
  @SuppressWarnings("unchecked")
  public Promise<T> doConnect(Bootstrap bootstrap, SocketAddress address, int remainingConnectAttempts) {
    Promise<T> promise = Promise.promise();

    try {
      ChannelFuture connectFuture = bootstrap.connect(address.host(), address.port());

      connectFuture.addListener(f -> {
        try {
        if (!f.isSuccess()) {
          promise.tryFail(f.cause());

          // Always close the channel on connect failure.
          // Netty allocates an ephemeral local port when bootstrap.connect() is
          // called. If the remote refuses or times out, the channel stays in a
          // half-open state and the port enters TIME_WAIT unless we explicitly
          // close it here.  Under load (150 users × 3 reroute attempts) this
          // exhausts the Windows/Linux ephemeral range (~28 000 ports) in seconds,
          // producing "Address already in use: connect" on every subsequent attempt.
          try {
            connectFuture.channel().close();
          } catch (Throwable ignore) {}

          if (connectionState == SocketConnectionState.CONNECTED
            || connectionState == SocketConnectionState.RECONNECTING
            || connectionState == SocketConnectionState.RECONNECTED) {

            setConnectionState(SocketConnectionState.RECONNECTED);
            startReconnectCycle(remainingConnectAttempts);
            return;
          }

          if (connectionState == SocketConnectionState.CREATED) {

            if (eventLoopGroup != null && ownsEventLoopGroup) {
              eventLoopGroup.shutdownGracefully();
              eventLoopGroup = null;
              mBootstrap = null;
            }

            if (connectionClosed != null) {
              connectionClosed.handle(null);
            }
          }

        } else {
          setConnectionState(
            getConnectionState() == SocketConnectionState.RECONNECTING
              ? SocketConnectionState.RECONNECTED
              : SocketConnectionState.CONNECTED
          );

          Channel ch = connectFuture.channel();
          if (ch instanceof SocketChannel) {
            setChannel((SocketChannel) ch);
          }

          if (onConnected() != null) {
            onConnected().handle((T) ch);
          }
          promise.tryComplete((T) ch);
        }
        } catch (Exception callbackError) { promise.tryFail(callbackError); }
      });

    } catch (Exception e) {
      promise.tryFail(e);
      if (exceptionCaught != null) {
        exceptionCaught.handle(e);
      }
    }

    return promise;
  }

  /**
   * Backward-compatible signature retained.
   *
   * Summary (EN):
   * - Delegates to the new doConnect(Bootstrap, SocketAddress, int) using the last assigned mBootstrap/remoteAddress.
   * - This keeps existing subclasses/consumers intact.
   *
   * @param remainingConnectAttempts remaining connect attempts for this operation
   * @return future for the t result
   */
  public Promise<T> doConnect(int remainingConnectAttempts) {
    return doConnect(mBootstrap, remoteAddress, remainingConnectAttempts);
  }

  /**
   * Requests graceful shutdown when the client owns its event loop group. An injected
   * group remains the injector's responsibility and produces an immediate success here.
   * @param handler callback for the shutdown outcome
   */
  public void close(Handler<AsyncResult<T>> handler) {
    if (eventLoopGroup == null || !ownsEventLoopGroup) {
      handler.handle(Future.succeededFuture());
      return;
    }

    eventLoopGroup.shutdownGracefully().addListener(l -> {
      if (l.isSuccess()) {
        handler.handle(Future.succeededFuture());
      } else {
        handler.handle(Future.failedFuture(l.cause()));
      }
    });
  }

  /**
   * Requests closure of the last connected channel and gracefully shuts down an
   * internally created event loop group. The supplier owns any injected group.
   */
  public void close() {
    try {
      if (channel != null) {
        channel.close();
      }
      if (eventLoopGroup != null && ownsEventLoopGroup) {
        eventLoopGroup.shutdownGracefully();
      }
      mBootstrap = null;
    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  /** {@return the channel} */
  public SocketChannel getChannel() {
    return channel;
  }

  /**
   * Sets the channel.
   *
   * @param channel new channel
   */
  public void setChannel(SocketChannel channel) {
    this.channel = channel;
  }

  /** {@return the remote address} */
  public SocketAddress getRemoteAddress() {
    return remoteAddress;
  }

  /**
   * Sets the remote address.
   *
   * @param remoteAddress new remote address
   * @return this network client
   */
  public AbstractNetworkClient<T, E> setRemoteAddress(SocketAddress remoteAddress) {
    this.remoteAddress = remoteAddress;
    return this;
  }

  /** {@return the context} */
  public Context getContext() {
    return context;
  }

  /**
   * Sets the context.
   *
   * @param context new context
   */
  public void setContext(Context context) {
    this.context = context;
  }

  /**
   * Sets the connection closed.
   *
   * @param onConnectionClosed callback for the connection outcome
   */
  public void onConnectionClosed(Handler<Void> onConnectionClosed) {
    this.connectionClosed = onConnectionClosed;
  }

  /** {@return the connection closed} */
  public Handler<Void> onConnectionClosed() {
    return this.connectionClosed;
  }

  /**
   * Set the Exception Caught handler.
   *
   * Summary (EN):
   * - Registers an exception handler that is invoked when connection attempts throw.
   * - Kept for backward compatibility.
   *
   * @param exceptionHandler callback for the exception event
   * @return this network client
   */
  public AbstractNetworkClient<T, E> onExceptionCaught(Handler<Throwable> exceptionHandler) {
    this.exceptionCaught = exceptionHandler;
    return this;
  }

  /** {@return the configuration} */
  public NetworkClientConfig getConfig() {
    return config;
  }

  /**
   * Sets the configuration.
   *
   * @param config new configuration
   */
  public void setConfig(NetworkClientConfig config) {
    this.config = config;
  }

  /** {@return the TLS context} */
  public SslContext getSslContext() {
    return sslContext;
  }

  /**
   * Sets the TLS context.
   *
   * @param sslContext new TLS context
   */
  public void setSslContext(SslContext sslContext) {
    this.sslContext = sslContext;
  }

  /** {@return the connection state} */
  public SocketConnectionState getConnectionState() {
    return connectionState;
  }

  /**
   * Sets the connection state.
   *
   * @param connectionState new connection state
   */
  public void setConnectionState(SocketConnectionState connectionState) {
    this.connectionState = connectionState;
  }

  /** {@return the connected} */
  public Handler<T> onConnected() {
    return connected;
  }

  /**
   * Sets the connected.
   *
   * @param connected callback for the connection outcome
   */
  public void onConnected(Handler<T> connected) {
    this.connected = connected;
  }

  /** {@return the event loop group} */
  public EventLoopGroup getEventLoopGroup() {
    return eventLoopGroup;
  }

  /**
   * Sets the EventLoopGroup.
   *
   * Summary (EN):
   * - Marks the group as externally managed (not owned), so close() won't shut it down.
   *
   * @param eventLoopGroup new event loop group
   */
  public void setEventLoopGroup(EventLoopGroup eventLoopGroup) {
    this.eventLoopGroup = eventLoopGroup;
    this.ownsEventLoopGroup = false;
  }

  /**
   * Returns whether this client owns its EventLoopGroup.
   *
   * Summary (EN):
   * - Useful for diagnostics and ensuring shared groups are not accidentally shutdown.
   *
   * @return the owns event loop group
   */
  public boolean ownsEventLoopGroup() {
    return ownsEventLoopGroup;
  }
}
