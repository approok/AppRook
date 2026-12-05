package com.approok.core.socket.tcp;

import com.approok.cache.CacheMessage;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Handler;
import com.approok.core.async.AsyncResult;
import com.approok.core.buffer.Buffer;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.tls.JksConfig;
import io.netty.channel.nio.NioEventLoopGroup;
import org.apache.commons.lang3.SerializationUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.SSLContext;
import java.io.IOException;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.InvalidClassException;
import java.io.Serializable;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class ClusterTcpPeerAuthenticationTest {
    private static final String HOST = "127.0.0.1";
    private static final String PASSWORD = "test-only";
    private static final Set<String> TLS_PROTOCOLS = Set.of("TLSv1.2");

    private record CacheValue(String value) implements Serializable {}

    @Test
    void authenticatedDecoderAcceptsKnownEnvelopesAndConfiguredCacheValues() throws Exception {
        CacheMessage<CacheValue> message = new CacheMessage<>();
        message.setValue(new CacheValue("value"));
        byte[] envelope = SerializationUtils.serialize(message);

        var defaultPolicy = new ClusterMessageDecoder(Set.of());
        assertInstanceOf(TCPMessage.class, defaultPolicy.read(SerializationUtils.serialize(new TCPMessage())));
        assertThrows(InvalidClassException.class, () -> defaultPolicy.read(envelope));
        assertThrows(InvalidClassException.class, () -> defaultPolicy.read(SerializationUtils.serialize(42)));
        assertThrows(InvalidClassException.class, () -> ClusterMessageDecoder.LEGACY.read(SerializationUtils.serialize(42)));

        var configured = new ClusterMessageDecoder(Set.of(CacheValue.class.getName()));
        assertEquals(message.getValue(), ((CacheMessage<?>) configured.read(envelope)).getValue());
        assertEquals(message.getValue(), ((CacheMessage<?>) ClusterMessageDecoder.LEGACY.read(envelope)).getValue());
    }

    @Test
    void copiedClientSettingsKeepIndependentClusterPolicies() {
        var generic = new NetworkClientConfig();
        var authenticated = generic.withClusterMessagePolicy(true, Set.of());
        var legacy = authenticated.withClusterMessagePolicy(false, Set.of());

        assertNull(generic.clusterMessages());
        assertTrue(authenticated.clusterMessages().requiresAuthentication());
        assertFalse(legacy.clusterMessages().requiresAuthentication());
        assertTrue(new NetworkClientConfig(authenticated).clusterMessages().requiresAuthentication());
    }

    @Test
    void clusterListenerRequiresCertificatesBeforeReportingConnections(@TempDir Path dir) throws Exception {
        Path serverKey = identity(dir, "server");
        Path clientKey = identity(dir, "client");
        KeyStore trustStore = KeyStore.getInstance("JKS");
        trustStore.load(null, null);
        trustStore.setCertificateEntry("server", certificate(serverKey, "server"));
        trustStore.setCertificateEntry("client", certificate(clientKey, "client"));
        Path trustFile = dir.resolve("cluster-trust.jks");
        try (var output = Files.newOutputStream(trustFile)) {
            trustStore.store(output, PASSWORD.toCharArray());
        }

        JksConfig serverIdentity = keyStore(serverKey);
        JksConfig clientIdentity = keyStore(clientKey);
        JksConfig trustedPeers = keyStore(trustFile);
        var runtimeConfig = new AppRookConfig();
        runtimeConfig.setContextThreadCount(1);
        runtimeConfig.setWorkerThreadCount(1);
        var runtime = new Context(runtimeConfig) {};
        runtime.setId("local");
        var listenerGroup = new NioEventLoopGroup(1);
        var clientGroup = new NioEventLoopGroup(1);
        var serverSettings = new TCPServerConfig().setMaxInboundFrameBytes(4096);
        serverSettings.setHost(HOST).setPort(freePort());
        serverSettings.setSsl(true).setKeyStoreConfig(serverIdentity).setTrustStoreConfig(trustedPeers)
                .setEnabledSecureTransportProtocols(TLS_PROTOCOLS);
        var clientSettings = new NetworkClientConfig().setMaxInboundFrameBytes(4096);
        clientSettings.setSsl(true).setKeyStoreConfig(clientIdentity).setTrustStoreConfig(trustedPeers)
                .setHostnameVerification(true).setEnabledSecureTransportProtocols(TLS_PROTOCOLS);
        var server = new TCPServer(runtime, serverSettings, listenerGroup, TCPServer.Kind.CLUSTER_COMMUNICATION);
        server.requireClusterPeerAuthentication(Set.of());
        var handshakeFailure = new CompletableFuture<Throwable>();
        var connections = new AtomicInteger();
        var delivered = new CompletableFuture<AbstractInteractMessage>();
        var messages = new AtomicInteger();
        server.onClientConnectionFailure(handshakeFailure::complete);
        server.onClientConnected(socket -> {
            connections.incrementAndGet();
            socket.handler(message -> {
                messages.incrementAndGet();
                delivered.complete(message);
            });
        });

        try {
            await(server::listen);
            int port = serverSettings.getPort();
            var trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trustManagers.init(trustStore);
            var noIdentity = SSLContext.getInstance("TLS");
            noIdentity.init(null, trustManagers.getTrustManagers(), null);
            try (var socket = (SSLSocket) noIdentity.getSocketFactory().createSocket(HOST, port)) {
                socket.setEnabledProtocols(new String[] { "TLSv1.2" });
                socket.setSoTimeout(5_000);
                assertThrows(IOException.class, socket::startHandshake);
            }
            assertInstanceOf(SSLException.class, handshakeFailure.get(5, SECONDS));
            assertEquals(0, connections.get());
            assertFalse(delivered.isDone());

            var authenticated = clientSettings.withClusterMessagePolicy(true, Set.of());
            var client = new TCPClient(runtime, authenticated, clientGroup);
            client.setRemoteAddress(com.approok.core.socket.SocketAddress.inetSocketAddress(port, HOST));
            TCPMessageSocket socket = await(client.connect()::onComplete);
            try {
                socket.writeAndFlush(new TCPMessage(Buffer.buffer("cluster message"))).sync();
                assertEquals("cluster message", delivered.get(5, SECONDS).getPayload().toString());
                assertEquals(1, connections.get());

                var cacheMessage = new CacheMessage<CacheValue>();
                cacheMessage.setValue(new CacheValue("application type requires explicit approval"));
                TCPMessageSocket reused = await(client.connect()::onComplete);
                try {
                    assertTrue(socket.requiresClusterPeerAuthentication());
                    assertTrue(reused.requiresClusterPeerAuthentication());
                    socket.writeAndFlush(cacheMessage).sync();
                    assertTrue(socket.closeFuture().await(5, SECONDS), "incompatible envelope should close the connection");
                    assertEquals(1, messages.get());
                } finally {
                    reused.close().syncUninterruptibly();
                }
            } finally {
                socket.close().syncUninterruptibly();
            }
        } finally {
            server.stop();
            listenerGroup.shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            clientGroup.shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            runtime.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            runtime.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            serverIdentity.getBuffer().release();
            clientIdentity.getBuffer().release();
            trustedPeers.getBuffer().release();
        }
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        var done = new CompletableFuture<T>();
        start.accept(result -> {
            if (result.succeeded()) done.complete(result.result());
            else done.completeExceptionally(result.cause());
        });
        return done.get(10, SECONDS);
    }

    private static int freePort() throws Exception {
        try (var socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        }
    }

    private static Path identity(Path dir, String alias) throws Exception {
        Path file = dir.resolve(alias + ".jks");
        Path keytool = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool");
        Process process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", alias,
                "-keyalg", "EC", "-dname", "CN=" + alias, "-ext", "SAN=IP:" + HOST,
                "-storetype", "JKS", "-keystore", file.toString(), "-storepass", PASSWORD, "-keypass", PASSWORD,
                "-noprompt").redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(20, SECONDS), "keytool timed out");
            assertEquals(0, process.exitValue(), () -> process.inputReader().lines().toList().toString());
            return file;
        } finally {
            process.destroyForcibly();
        }
    }

    private static java.security.cert.Certificate certificate(Path store, String alias) throws Exception {
        return KeyStore.getInstance(store.toFile(), PASSWORD.toCharArray()).getCertificate(alias);
    }

    private static JksConfig keyStore(Path path) {
        return new JksConfig().setKeySotoreFile(path).setPassword(PASSWORD);
    }
}
