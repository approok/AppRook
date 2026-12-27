package com.approok.web.http;

import java.io.IOException;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.concurrent.RejectedExecutionException;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.http.HttpServerDiagnostics.Kind;
import com.approok.core.socket.http.HttpServerDiagnostics.Listener;
import com.approok.core.socket.tcp.AbstractTCPServerConfig;
import com.approok.core.threading.AppRookThreadFactory;
import com.approok.core.traffic.GatewayIngress;
import com.approok.core.traffic.GatewaySourceHistory;
import com.approok.core.traffic.TrafficDiagnostics.CountryData;
import com.approok.web.app.GatewayApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.client.HttpProxyClientPool;

import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.Channel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.codec.http.cors.CorsConfig;

/**
 * Listener for gateway proxy traffic. Install a request handler before binding and use a
 * {@link com.approok.web.app.GatewayApplication} as its context. The listener creates one
 * upstream pool shared by accepted channels and closes it during shutdown.
 */
public class HttpProxyServer extends AbstractServer<HttpMessageSocket<HttpRequest>> {

  private HttpProxyRequestHandler requestHandler;
  private Handler<Void> closeHandler;
  private volatile Listener listenerObservation;
  private volatile Channel listener;
  private volatile boolean stopping;

  /** {@return whether the bound listener is active and the proxy has not started stopping} */
  public boolean isAcceptingTraffic() {
    Channel bound = listener;
    return bound != null && bound.isActive() && !stopping;
  }

  /**
   * Registers a callback for close.
   *
   * @param handler callback for the operation result
   * @return this HTTP proxy server
   */
  public HttpProxyServer onClose(Handler<Void> handler) { closeHandler = handler; return this; }

  /**
   * Shared upstream client used by all inbound channels.
   * Must reuse the server's worker EventLoopGroup to avoid creating excessive threads and to reduce fd/port pressure.
   */
  private HttpProxyClientPool proxyClient;

  /**
   * Creates a gateway listener from HTTP server settings.
   *
   * @param context hosting gateway application
   * @param tcpServerConfig listener configuration
   */
  public HttpProxyServer(Context context, HttpServerConfig tcpServerConfig) {
    super(context, tcpServerConfig);
  }

  /**
   * Creates a gateway listener at a supplied host and port using default HTTP settings.
   *
   * @param context hosting gateway application
   * @param host host or interface to bind
   * @param port listener port
   */
  public HttpProxyServer(Context context, String host, int port) {
    super(context, host, port);
    try {
      setConfig(new HttpServerConfig().setHost(host).setPort(port));
    } catch (Exception e) {
      e.printStackTrace();
    }
  }

  /**
   * Creates the shared upstream pool and binds the listener. Accepted channels use the configured
   * routing handler to select upstream destinations.
   *
   * @param handler receives the listening server or a bind failure
   */
  @Override
  public void listen(Handler<AsyncResult<AbstractServer<HttpMessageSocket<HttpRequest>>>> handler) {
    HttpServerConfig config = getConfig();
    Listener observation = getContext().httpServerDiagnostics().register(Kind.GATEWAY, config.isSsl(),
        config.getRootPath(), getAddress(), config.getHost(), config.getPort());
    listenerObservation = observation;
    try {
      var cors = config.getCorsConfig().toNettyCorsConfig();
      // The gateway block is optional. Capture its settings for this listener start.
      GatewayConfig gateway = ((GatewayApplication) getContext()).getGatewayConfig();
      GatewayConfig effective = gateway != null ? gateway : GatewayConfig.getDefault();
      HttpClientConfig clientCfg = effective.getProxyClientConfig() != null
          ? effective.getProxyClientConfig() : new HttpClientConfig();
      String countryFile = effective.getTrafficCountryFile();
      getContext().runOnWorker(ignored -> {
        var prepared = prepareIngress(countryFile);
        try {
          getContext().runOnContext(onContext -> startProxy(prepared, clientCfg, observation, cors, handler));
        } catch (RejectedExecutionException failure) {
          failProxy(observation, failure, handler);
        }
      });
    } catch (RuntimeException failure) {
      failProxy(observation, failure, handler);
    }
  }

  private AsyncResult<GatewayIngress> prepareIngress(String countryFile) {
    try {
      return Future.succeededFuture(configureIngress(countryFile));
    } catch (RuntimeException failure) {
      return Future.failedFuture(failure);
    }
  }

  private synchronized Future<Channel> bindProxy(HttpClientConfig clientCfg, Listener observation,
      GatewayIngress ingress, CorsConfig cors) {
    if (stopping) return Future.failedFuture("Gateway HTTP endpoint stopped during initialization");
    final int workerThreadCount = getEventLoopGroup().executorCount();

    // We pass the server worker group so all outbound connects share the same threads.
    this.proxyClient = new HttpProxyClientPool(getContext(), clientCfg, getWorkerGroup(), workerThreadCount);

    // Boss/Worker separation — critical for proxy throughput under load.
    //
    // AbstractServer.initEventLoops() sets mBossGroup == mWorkerGroup (same NioEventLoopGroup).
    // That means accept() calls compete with I/O and upstream-connect callbacks for the
    // same thread pool.  Under 150 concurrent users all threads can be busy draining
    // upstream sockets while new inbound SYNs queue up in the OS backlog — eventually
    // the backlog fills and clients get ECONNREFUSED.
    //
    // Fix: override mBossGroup with a dedicated 1-thread group so accept() never
    // starves I/O threads.  A single boss thread is sufficient because the OS does
    // the actual TCP handshake — boss just calls accept() and hands off.
    if (mBossGroup == mWorkerGroup) {
      mBossGroup = new NioEventLoopGroup(1,
          new AppRookThreadFactory("wilabs-" + getThreadFactoryPrefix() + "-boss-" + getAddress().host() + "-"));
      getContext().logger().info(
          "HttpProxyServer: dedicated boss group created (1 thread). Worker threads=" + workerThreadCount);
    }

    ServerBootstrap b = new ServerBootstrap();
    getConfig().initSocketWorker(b, getAddress().isDomainSocket());

    b.group(mBossGroup, mWorkerGroup)
      .channel(HttpServerSocketChannel.class)
      .childHandler(new HttpProxyServerChannelInitializer(this, getConfig(), proxyClient, observation, ingress, cors));

    return doBind(b);
  }

  private void startProxy(AsyncResult<GatewayIngress> prepared, HttpClientConfig clientCfg, Listener observation,
      CorsConfig cors, Handler<AsyncResult<AbstractServer<HttpMessageSocket<HttpRequest>>>> handler) {
    if (prepared.failed()) {
      failProxy(observation, prepared.cause(), handler);
      return;
    }
    GatewayIngress ingress = prepared.result();
    Future<Channel> bind;
    try {
      bind = bindProxy(clientCfg, observation, ingress, cors);
    } catch (RuntimeException failure) {
      failProxy(observation, failure, handler);
      return;
    }
    bind.onComplete(ar -> {
      if (ar.failed()) {
        failProxy(observation, ar.cause(), handler);
        return;
      }
      Channel listener = ar.result();
      try {
        if (stopping) throw new IllegalStateException("Gateway HTTP endpoint stopped during initialization");
        observation.bound(listener);
        this.listener = listener;
        var history = ingress.sourceHistory();
        if (history != null) history.start();
        listener.closeFuture().addListener(ignored -> {
          if (history != null) history.stop();
          if (closeHandler != null) closeHandler.handle(null);
        });
        getContext().logger().info("Server Started -> " + this);

        final HttpProxyClientPool capturedClient = this.proxyClient;

        // Stats log every 60 s (periodic health snapshot).
        getWorkerGroup().scheduleAtFixedRate(() -> {
          try {
            getContext().logger().info(capturedClient.getStats());
          } catch (Throwable ignore) {}
        }, 60, 60, java.util.concurrent.TimeUnit.SECONDS);

        // Idle socket eviction.
        final long evictAfterMs = clientCfg.getIdleSocketTimeout();
        if (evictAfterMs > 0) {
          // Run eviction at half the idle timeout so a socket is never kept
          // longer than evictAfterMs before the scheduler sees it.
          // Guard against sub-second configs: ensure at least 1 second.
          final long evictIntervalSec = Math.max(1L, (evictAfterMs / 2L + 999L) / 1000L);
          getContext().logger().info(
              "HttpProxyServer: idle eviction enabled evictAfterMs=" + evictAfterMs + " intervalSec=" + evictIntervalSec);
          getWorkerGroup().scheduleAtFixedRate(() -> {
            try {
              capturedClient.evictIdleSockets(evictAfterMs);
            } catch (Throwable ignore) {}
          }, evictIntervalSec, evictIntervalSec, java.util.concurrent.TimeUnit.SECONDS);
        } else {
          getContext().logger().warn("HttpProxyServer: idle eviction disabled (idleSocketTimeout=" + evictAfterMs + ")");
        }

      } catch (RuntimeException failure) {
        observation.failed();
        listener.close().addListener(ignored -> failProxy(observation, failure, handler));
        return;
      }
      handler.handle(Future.succeededFuture(this));
    });
  }

  private void failProxy(Listener observation, Throwable failure,
      Handler<AsyncResult<AbstractServer<HttpMessageSocket<HttpRequest>>>> handler) {
    observation.failed();
    try {
      if (proxyClient != null) proxyClient.closeAll();
    } catch (RuntimeException cleanup) {
      if (cleanup != failure) failure.addSuppressed(cleanup);
    }
    super.stop();
    handler.handle(Future.failedFuture(failure));
  }

  GatewayIngress configureIngress(String legacyCountryFile) {
    var context = getContext();
    var traffic = context.trafficDiagnostics();
    var telemetry = context.getAppRookConfig().getTelemetryConfig();
    var cluster = context.cluster();
    var history = GatewaySourceHistory.open(telemetry == null ? null : telemetry.gatewayUniqueIp(),
        context.telemetryCalendarClock(), cluster == null ? context.name() : cluster.getName(), context.id());
    String countryFile = traffic.config().countryFile() == null ? legacyCountryFile : traffic.config().countryFile();
    if (countryFile == null) return traffic.enableGateway(ignored -> null, CountryData.NOT_CONFIGURED, history);
    try {
      return traffic.enableGateway(IpCountryRanges.load(Path.of(countryFile)), CountryData.AVAILABLE, history);
    } catch (IOException | InvalidPathException failure) {
      getContext().logger().warn("Gateway traffic country data could not be loaded. Public addresses will be unclassified.");
      return traffic.enableGateway(ignored -> null, CountryData.UNAVAILABLE, history);
    }
  }

  @Override
  public HttpServerConfig getConfig() {
    return (HttpServerConfig) super.getConfig();
  }

  @Override
  public void setConfig(AbstractTCPServerConfig config) {
    super.setConfig(config);
  }

  /**
   * Returns the routing extension used to look up upstream endpoints.
   *
   * @return installed routing handler, or {@code null} before assignment
   */
  public HttpProxyRequestHandler requestHandler() {
    return requestHandler;
  }

  /**
   * Installs routing for incoming requests. Configure before listening.
   *
   * @param requestHandler handler that resolves upstream endpoints
   */
  public void requestHandler(HttpProxyRequestHandler requestHandler) {
    this.requestHandler = requestHandler;
  }

  @Override
  public String getThreadFactoryPrefix() {
    return getConfig().isSsl() ? "https" : "http";
  }

  /**
   * Returns the current upstream pool, normally created during {@link #listen(Handler)}.
   *
   * @return upstream pool, or {@code null} before setup
   */
  public HttpProxyClientPool getProxyClient() {
    return proxyClient;
  }

  /**
   * Sets the proxy client.
   *
   * @param proxyClient new proxy client
   */
  public void setProxyClient(HttpProxyClientPool proxyClient) {
    this.proxyClient = proxyClient;
  }

  /**
   * Stops the proxy server and releases all upstream pool resources.
   *
   * <p>Calls {@link HttpProxyClientPool#closeAll()} before delegating to the
   * parent shutdown so that every idle upstream socket in the pool is closed
   * with a proper TCP FIN (not leaked into TIME_WAIT by the OS).  Without this,
   * idle pool sockets stay open until the JVM exits, occupying ephemeral ports
   * and preventing them from being reused.</p>
   */
  @Override
  public void stop() {
    synchronized (this) { stopping = true; }
    Listener observation = listenerObservation;
    if (observation != null) observation.stopping();
    if (closeHandler != null) closeHandler.handle(null);
    try {
      if (proxyClient != null) {
        proxyClient.closeAll();
      }
    } catch (Throwable ignore) {}
    super.stop();
  }
}
