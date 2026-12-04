package com.approok.web.http;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.log.Logger;
import com.approok.web.config.*;
import com.approok.web.http.client.HttpProxyClientPool;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.channel.*;
import io.netty.channel.group.*;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.handler.codec.http.*;
import io.netty.util.concurrent.GlobalEventExecutor;
import static org.junit.jupiter.api.Assertions.*;

public final class ProxyTestSupport implements AutoCloseable {
    public final NioEventLoopGroup group = new NioEventLoopGroup(3);
    public final NioEventLoopGroup frontend = new NioEventLoopGroup(1);
    public final Context context;
    public final HttpServerConfig serverConfig = new HttpServerConfig();
    public final HttpProxyServer server;
    public final HttpProxyClientPool pool;
    public final HttpEndpoint endpoint;
    public final ChannelGroup channels = new DefaultChannelGroup(GlobalEventExecutor.INSTANCE);
    public final BlockingQueue<ChannelHandlerContext> requests = new LinkedBlockingQueue<>();
    public final BlockingQueue<String> requestBodies = new LinkedBlockingQueue<>();
    public final java.util.concurrent.atomic.AtomicInteger connections = new java.util.concurrent.atomic.AtomicInteger();
    public java.util.function.Supplier<HttpProxySourceHandlerAdapter> adapterFactory = this::adapter;

    public ProxyTestSupport(HttpClientConfig config) throws Exception {
        AppRookConfig wc = AppRookConfig.defaultConfig(); wc.setCachePersistenceDirectory(null); wc.setContextThreadCount(1); wc.setWorkerThreadCount(1);
        context = new Context(wc) {}; context.logger(Logger.create());
        serverConfig.setHost("127.0.0.1"); serverConfig.setPort(0); serverConfig.setRootPath("/api"); serverConfig.setWorkerThreads(1);
        server = new HttpProxyServer(context, serverConfig);
        pool = new HttpProxyClientPool(context, config, group, 3);
        Channel backend = new ServerBootstrap().group(group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    protected void initChannel(Channel channel) {
                        connections.incrementAndGet(); channels.add(channel);
                        channel.pipeline().addLast(new HttpServerCodec(), new HttpObjectAggregator(9 * 1024 * 1024),
                                new SimpleChannelInboundHandler<FullHttpRequest>() {
                                    protected void channelRead0(ChannelHandlerContext ctx, FullHttpRequest request) {
                                        requestBodies.add(request.content().toString(StandardCharsets.UTF_8));
                                        requests.add(ctx);
                                    }
                                });
                    }
                }).bind("127.0.0.1", 0).sync().channel();
        channels.add(backend);
        endpoint = new HttpEndpoint(HttpScheme.HTTP, "127.0.0.1", ((InetSocketAddress) backend.localAddress()).getPort());
        server.requestHandler((request, channel, handler) -> handler.handle(Future.succeededFuture(endpoint)));
    }
    public HttpProxySourceHandlerAdapter adapter() {
        return new HttpProxySourceHandlerAdapter(server, serverConfig, GatewayConfig.getDefault(), pool);
    }
    public Socket client() throws Exception {
        Channel listener = new ServerBootstrap().group(frontend).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    protected void initChannel(Channel ch) {
                        channels.add(ch);
                        WiLabsHttpRequestDecoder decoder = new WiLabsHttpRequestDecoder(serverConfig);
                        ch.pipeline().addLast(decoder, new WiLabsHttpResponseEncoder(decoder), adapterFactory.get());
                    }
                }).bind("127.0.0.1", 0).sync().channel();
        channels.add(listener);
        Socket socket = new Socket("127.0.0.1", ((InetSocketAddress) listener.localAddress()).getPort());
        socket.setSoTimeout(4000);
        return socket;
    }
    public ChannelHandlerContext request() throws Exception {
        ChannelHandlerContext result = requests.poll(3, TimeUnit.SECONDS);
        assertNotNull(result, "backend did not receive request"); return result;
    }
    public static void send(Socket socket, String request) throws Exception {
        socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII)); socket.getOutputStream().flush();
    }
    public static String headers(Socket socket) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while (!out.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
            int value = socket.getInputStream().read();
            if (value < 0) break;
            out.write(value);
            if (out.size() > 16384) fail("Unexpected response headers");
        }
        return out.toString(StandardCharsets.US_ASCII);
    }
    public static void await(BooleanSupplier condition) throws Exception {
        long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (!condition.getAsBoolean() && System.nanoTime() < until) Thread.sleep(5);
        assertTrue(condition.getAsBoolean(), "condition did not become true");
    }
    public static <T> T result(Future<T> future) throws Exception {
        CompletableFuture<T> value = new CompletableFuture<>();
        future.onSuccess(value::complete).onFailure(value::completeExceptionally);
        return value.get(4, TimeUnit.SECONDS);
    }
    public void close() throws Exception {
        pool.closeAll(); channels.close().awaitUninterruptibly();
        frontend.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        group.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        server.getWorkerGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
    }
}
