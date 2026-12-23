package com.approok.core.socket.tcp;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.SecurityProfile;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import io.netty.channel.nio.NioEventLoopGroup;
import org.junit.jupiter.api.Test;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class TCPFrameLimitTransportTest {
    private static final String HOST = "127.0.0.1";
    private static final int LIMIT = 4096;

    @Test
    void boundedServerAcceptsLegacyClientFramesAndClosesOnOversize() throws Exception {
        verifyLoopback(true);
    }

    @Test
    void boundedClientAcceptsLegacyServerFramesAndClosesOnOversize() throws Exception {
        verifyLoopback(false);
    }

    @Test
    void clusterConfigAppliesFiniteDefaultAndPropagatesConfiguredLimit() {
        var cluster = new CommunicationSpiConfig();
        var client = cluster.getClientConfig();
        var server = cluster.getServerConfig();
        assertEquals(8 * 1024 * 1024, client.getMaxInboundFrameBytes());
        assertEquals(8 * 1024 * 1024, server.getMaxInboundFrameBytes());

        cluster.setMaxInboundFrameBytes(LIMIT);
        assertEquals(LIMIT, new NetworkClientConfig(client).getMaxInboundFrameBytes());
        assertEquals(LIMIT, new TCPServerConfig(server).getMaxInboundFrameBytes());
        assertThrows(IllegalArgumentException.class, () -> cluster.setMaxInboundFrameBytes(-1));
    }

    private static void verifyLoopback(boolean limitOnServer) throws Exception {
        int port = freePort();
        var runtimeConfig = new AppRookConfig();
        runtimeConfig.setSecurityProfile(SecurityProfile.DEVELOPMENT);
        runtimeConfig.setContextThreadCount(1);
        runtimeConfig.setWorkerThreadCount(1);
        var runtime = new Context(runtimeConfig) {};
        runtime.setId("frame-limit-test");

        var listenerGroup = new NioEventLoopGroup(1);
        var clientGroup = new NioEventLoopGroup(1);
        var listenSettings = new TCPServerConfig().setMaxInboundFrameBytes(limitOnServer ? LIMIT : 0);
        listenSettings.setHost(HOST).setPort(port);
        var server = new TCPServer(runtime, listenSettings, listenerGroup, TCPServer.Kind.CLUSTER_COMMUNICATION);
        var peer = new CompletableFuture<TCPMessageSocket>();
        server.onClientConnected(peer::complete);

        try {
            await(server::listen);
            var connectSettings = new NetworkClientConfig().setMaxInboundFrameBytes(limitOnServer ? 0 : LIMIT)
                    .withClusterMessagePolicy(false, java.util.Set.of());
            var client = new TCPClient(runtime, connectSettings, clientGroup)
                    .setRemoteAddress(SocketAddress.inetSocketAddress(port, HOST));
            TCPMessageSocket outbound = await(client.connect()::onComplete);
            TCPMessageSocket inbound = peer.get(5, SECONDS);
            TCPMessageSocket receiver = limitOnServer ? inbound : outbound;
            TCPMessageSocket sender = limitOnServer ? outbound : inbound;

            var delivered = new CompletableFuture<String>();
            var count = new AtomicInteger();
            receiver.eventLoop().submit(() -> receiver.handler(message -> {
                count.incrementAndGet();
                delivered.complete(message.getPayload().toString());
            })).sync();

            try {
                sender.writeAndFlush("ordinary cluster message").sync();
                assertEquals("ordinary cluster message", delivered.get(5, SECONDS));
                sender.writeAndFlush("x".repeat(LIMIT * 2)).sync();
                assertTrue(receiver.closeFuture().await(5, SECONDS), "over-limit frame must close the receiver");
                assertEquals(1, count.get());
            } finally {
                outbound.close().syncUninterruptibly();
                inbound.close().syncUninterruptibly();
            }
        } finally {
            server.stop();
            listenerGroup.shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            clientGroup.shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            runtime.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            runtime.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
        }
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        var result = new CompletableFuture<T>();
        start.accept(outcome -> {
            if (outcome.succeeded()) result.complete(outcome.result());
            else result.completeExceptionally(outcome.cause());
        });
        return result.get(10, SECONDS);
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }
}
