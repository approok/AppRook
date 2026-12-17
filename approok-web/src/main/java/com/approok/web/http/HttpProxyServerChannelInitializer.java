package com.approok.web.http;

import java.net.InetSocketAddress;
import java.util.function.BooleanSupplier;

import com.approok.core.socket.AbstractNetworkSocket;
import com.approok.core.socket.AbstractServer;
import com.approok.core.socket.AbstractServerChannelInitializer;
import com.approok.core.socket.http.HttpServerDiagnostics.Listener;
import com.approok.core.traffic.GatewayIngress;
import com.approok.web.app.GatewayApplication;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.client.HttpProxyClientPool;

import io.netty.channel.ChannelOption;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.http.cors.CorsConfig;
import io.netty.handler.codec.http.cors.CorsHandler;
import io.netty.handler.ssl.SslHandler;

/**
 * Installs the proxy pipeline on accepted sockets. The handler uses the supplied shared upstream pool.
 */
public class HttpProxyServerChannelInitializer
    extends AbstractServerChannelInitializer<HttpMessageSocket<HttpRequest>, HttpRequest> {

  private final HttpProxyClientPool proxyClient;
  private final Listener observation;
  private final GatewayIngress ingress;
  private final CorsConfig cors;

  /**
   * Creates a HTTP proxy server channel initializer with the supplied server, server configuration and proxy client.
   *
   * @param server server for this operation
   * @param serverConfig server configuration for this operation
   * @param proxyClient proxy client for this operation
   */
  public HttpProxyServerChannelInitializer(
      AbstractServer<HttpMessageSocket<HttpRequest>> server,
      HttpServerConfig serverConfig,
      HttpProxyClientPool proxyClient) {
    this(server, serverConfig, proxyClient, null, null, serverConfig.getCorsConfig().toNettyCorsConfig());
  }

  HttpProxyServerChannelInitializer(AbstractServer<HttpMessageSocket<HttpRequest>> server,
      HttpServerConfig serverConfig, HttpProxyClientPool proxyClient, Listener observation, GatewayIngress ingress, CorsConfig cors) {
    super(server, serverConfig);
    this.proxyClient = proxyClient;
    this.observation = observation;
    this.ingress = ingress;
    this.cors = cors;
  }

  @Override
  protected void initChannel(AbstractNetworkSocket<HttpRequest> ch) throws Exception {
    super.initChannel(ch);

    ch.config().setAutoRead(false);
    ch.config().setOption(ChannelOption.AUTO_READ, false);

    HttpMessageSocket<HttpRequest> socket = (HttpMessageSocket<HttpRequest>) ch;

    if (ch.pipeline().get("ssl") != null) {
      SslHandler sslHandler = (SslHandler) ch.pipeline().get("ssl");
      sslHandler.handshakeFuture().addListener(f -> {
        if (f.isSuccess()) {
          if (getServer().getClientConnected() != null) {
            getServer().getClientConnected().handle(socket);
          }
        } else {
          if (getServer().getClientConnectionFailure() != null) {
            getServer().getClientConnectionFailure().handle(f.cause());
          }
          if (ch.exceptionCaught() != null) {
            ch.exceptionCaught().handle(f.cause());
          }
          ch.close();
        }
      });
    }

    WiLabsHttpRequestDecoder decoder = new WiLabsHttpRequestDecoder(getServer().getConfig());
    ch.pipeline().addLast("requestDecoder", decoder);
    ch.pipeline().addLast("responseEncoder", new WiLabsHttpResponseEncoder(decoder));
    if (observation != null) ch.pipeline().addLast("httpRequestMeter", new HttpRequestMeter(observation,
            getServer().getContext(), com.approok.core.telemetry.RuntimeTracer.Kind.GATEWAY));
    if (ingress != null) ch.pipeline().addLast("gatewayIngressTraffic", ingressHandler(ingress));


    GatewayConfig gw = ((GatewayApplication) getServer().getContext()).getGatewayConfig();
    // Programmatic usage may skip setGatewayConfig() — fall back to safe defaults
    // rather than letting HttpProxySourceHandlerAdapter throw NPE in its constructor.
    if (gw == null) {
      gw = GatewayConfig.getDefault();
    }

    var proxyHandler = new HttpProxySourceHandlerAdapter(getServer(), getServer().getConfig(), gw, proxyClient);
    if (cors.isCorsSupportEnabled()) {
      ch.pipeline().addLast("cors", corsHandler(cors, proxyHandler::acceptsRequestHead));
    }
    ch.pipeline().addLast("proxyHandler", proxyHandler);

    if (!getServerConfig().isSsl() && getServer().getClientConnected() != null) {
      getServer().getClientConnected().handle(socket);
    }
  }

  static CorsHandler corsHandler(CorsConfig cors, BooleanSupplier acceptsRequestHead) {
    return new CorsHandler(cors) {
      @Override
      public void channelRead(ChannelHandlerContext ctx, Object message) throws Exception {
        if (message instanceof io.netty.handler.codec.http.HttpRequest request
            && (!request.decoderResult().isSuccess() || !acceptsRequestHead.getAsBoolean())) {
          // Use the proxy's existing rejection path without changing the active request's CORS state.
          ctx.fireChannelRead(message);
          return;
        }
        super.channelRead(ctx, message);
      }
    };
  }

  static ChannelInboundHandlerAdapter ingressHandler(GatewayIngress ingress) {
    return new ChannelInboundHandlerAdapter() {
      private GatewayIngress.Peer peer;

      @Override
      public void channelRead(ChannelHandlerContext context, Object message) {
        if (message instanceof HttpRequest request && request.decoderResult().isSuccess()) {
          if (peer == null) {
            var remote = context.channel().remoteAddress();
            peer = ingress.observePeer(remote instanceof InetSocketAddress address ? address.getAddress() : null);
          }
          peer.record();
        }
        context.fireChannelRead(message);
      }
    };
  }

  @Override
  public HttpProxyServer getServer() {
    return (HttpProxyServer) super.getServer();
  }

  /** {@return the proxy client} */
  public HttpProxyClientPool getProxyClient() {
    return proxyClient;
  }
}
