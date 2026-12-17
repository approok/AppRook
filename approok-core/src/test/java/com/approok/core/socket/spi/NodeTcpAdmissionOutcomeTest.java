package com.approok.core.socket.spi;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.Future;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.cluster.discovery.TCPDiscovery;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.core.tls.SSLContextHelper;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.TcpMessageCode;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Proxy;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketImpl;
import java.net.SocketOption;
import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.channels.spi.SelectorProvider;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Timeout(45)
class NodeTcpAdmissionOutcomeTest {
    private static final String HOST = "127.0.0.1";
    private static final String PASSWORD = "fixture-only";
    private static final String STORE_TYPE = "PKCS12";
    private static final String CLUSTER = "c3cc363b-f009-4fc0-93ac-ea8dfd7dd056";
    private static final String LOCAL = "863fdcd0-3391-416b-a9b8-6bc29cfc2a29";
    private static final String FIRST = "95d9c941-35bd-4a78-8a1e-9ebe4f4a4c73";
    private static final String SECOND = "4bfade31-05e4-4a0b-a4c0-e38828fe4a32";
    private static final String EXISTING_ID = "existing-member";
    private static final String NEXT_ID = "next-member";

    @TempDir
    static Path fixtureDir;
    private static Path localKeys;
    private static Path firstKeys;
    private static Path secondKeys;
    private static Path trustKeys;

    @BeforeAll
    static void createIndependentLocalTlsMaterial() throws Exception {
        trustKeys = fixtureDir.resolve("trust.p12");
        localKeys = createKeys("local", LOCAL);
        firstKeys = createKeys("first", FIRST);
        secondKeys = createKeys("second", SECOND);
    }

    @Test
    void rejectsAndClosesTheIncompatibleNodeChannelWithoutEvictingTheRegisteredMember() throws Exception {
        var settings = AppRookConfig.defaultConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(1);
        var owner = new Context(settings) {};
        var cluster = new Cluster();
        var address = SocketAddress.inetSocketAddress(0, HOST);
        var node = new CommunicationSpiConfig(address).setRequirePeerAuthentication(true);
        var discoveryConfig = new DiscoveryConfig(address).setDiscoveryType(DiscoveryType.TCP);
        configure(node, localKeys);
        configure(discoveryConfig, localKeys);
        cluster.setContext(owner);
        cluster.setClusterConfig(new ClusterConfig("independent-admission").setClusterId(CLUSTER)
                .setCommunicationSpiConfig(node).setDiscoverySpiConfig(discoveryConfig));
        cluster.setNodes(new ConcurrentHashMap<>());
        var communication = new CommunicationSpi(owner, cluster, node);
        cluster.setCommunicationSpi(communication);
        owner.cluster(cluster);
        var discovery = new TCPDiscovery(owner, discoveryConfig);
        cluster.setDiscoverySpi(discovery);

        try (var firstDiscovery = handshake(node, firstKeys);
                var firstIncoming = handshake(node, firstKeys);
                var firstOutgoingPair = handshake(node, firstKeys);
                var secondDiscovery = handshake(node, secondKeys);
                var incompatible = handshake(node, secondKeys);
                var compatible = handshake(node, secondKeys)) {
            var firstOutgoing = firstOutgoingPair.server;
            var reset = new CompletableFuture<Void>();
            discovery.resetCommPort(result -> {
                if (result.succeeded()) reset.complete(null);
                else reset.completeExceptionally(result.cause());
            });
            reset.get(5, SECONDS);
            var registry = admissionRegistry(discovery);

            var member = new ClusterNode();
            member.setId(EXISTING_ID);
            var pending = expect(registry, identity(FIRST), firstDiscovery.server, EXISTING_ID);
            assertTrue(CommunicationSpi.admitNodeSocket(discovery,
                    TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED, EXISTING_ID, firstIncoming.server));
            firstIncoming.server.state.runPendingTasks();
            confirm(registry, pending, member, firstOutgoing);
            firstIncoming.server.state.runPendingTasks();

            assertEquals(Map.of(EXISTING_ID, member), cluster.getNodes());
            assertEquals(Map.of(EXISTING_ID, firstIncoming.server), communication.getCommClients());
            assertSame(firstOutgoing, member.getComSocket());
            expect(registry, identity(SECOND), secondDiscovery.server, NEXT_ID);

            assertTrue(incompatible.server.isActive());
            assertFalse(incompatible.server.closeFuture().isDone());
            assertFalse(CommunicationSpi.admitNodeSocket(discovery,
                    TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED, EXISTING_ID, incompatible.server));
            incompatible.server.state.runPendingTasks();
            assertTrue(incompatible.server.closeFuture().isSuccess(), "the product must complete channel closure");
            assertEquals(Map.of(EXISTING_ID, member), cluster.getNodes());
            assertEquals(Map.of(EXISTING_ID, firstIncoming.server), communication.getCommClients());
            assertSame(firstOutgoing, member.getComSocket());
            assertTrue(firstIncoming.server.isActive());
            assertTrue(firstOutgoing.isActive());

            assertTrue(CommunicationSpi.admitNodeSocket(discovery,
                    TcpMessageCode.TCP_CLUSTER_NODE_COM_SOCKET_CREATED, NEXT_ID, compatible.server));
            compatible.server.state.runPendingTasks();
            assertTrue(compatible.server.isActive());
            assertFalse(compatible.server.closeFuture().isDone());
        } finally {
            var context = owner.getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
            var worker = owner.getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
            assertTrue(context.await(5, SECONDS) && context.isSuccess());
            assertTrue(worker.await(5, SECONDS) && worker.isSuccess());
        }
    }

    // Access only the existing registry fixture setup. Admission and closure use the direct product method above.
    private static Object admissionRegistry(TCPDiscovery discovery) throws Exception {
        var field = TCPDiscovery.class.getDeclaredField("secureChannels");
        field.setAccessible(true);
        return field.get(discovery);
    }

    private static Object expect(Object registry, String identity, MemorySocket discovery, String nodeId)
            throws Exception {
        var action = registry.getClass().getDeclaredMethod("expect", String.class, TCPMessageSocket.class, String.class);
        action.setAccessible(true);
        return action.invoke(registry, identity, discovery, nodeId);
    }

    private static void confirm(Object registry, Object pending, ClusterNode member, MemorySocket route)
            throws Exception {
        var writerType = Class.forName(registry.getClass().getName() + "$JoinConfirmation");
        var writer = Proxy.newProxyInstance(writerType.getClassLoader(), new Class<?>[] {writerType},
                (proxy, method, args) -> route.state.newSucceededFuture());
        var action = registry.getClass().getDeclaredMethod(
                "confirm", pending.getClass(), ClusterNode.class, TCPMessageSocket.class, writerType);
        action.setAccessible(true);
        var confirmed = (Future<?>) action.invoke(registry, pending, member, route, writer);
        assertTrue(confirmed.succeeded(), () -> "fixture member confirmation: " + confirmed.cause());
    }

    private static TlsPair handshake(CommunicationSpiConfig listener, Path clientKeys) throws Exception {
        var clientSettings = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(0, HOST));
        configure(clientSettings, clientKeys);
        var serverSsl = SSLContextHelper.create(listener.getServerConfig()).forServer(true)
                .newHandler(UnpooledByteBufAllocator.DEFAULT);
        var server = new MemorySocket(new EmbeddedChannel(serverSsl));
        var client = new MemorySocket(new EmbeddedChannel());
        try {
            new TCPClient(null, clientSettings.getClientConfig(), HOST, 0).initSslHandler(client, client.pipeline());
            var clientSsl = client.pipeline().get(SslHandler.class);
            for (int flight = 0; flight < 32
                    && !(clientSsl.handshakeFuture().isDone() && serverSsl.handshakeFuture().isDone()); flight++) {
                transfer(client.state, server.state);
                transfer(server.state, client.state);
            }
            assertTrue(clientSsl.handshakeFuture().isSuccess(), () -> "client TLS: " + clientSsl.handshakeFuture().cause());
            assertTrue(serverSsl.handshakeFuture().isSuccess(), () -> "server TLS: " + serverSsl.handshakeFuture().cause());
            return new TlsPair(client, server);
        } catch (Throwable failure) {
            client.closeEmbedded();
            server.closeEmbedded();
            throw failure;
        }
    }

    private static void transfer(EmbeddedChannel from, EmbeddedChannel to) {
        from.runPendingTasks();
        Object traffic;
        while ((traffic = from.readOutbound()) != null) to.writeInbound(traffic);
    }

    private static void configure(CommunicationSpiConfig transport, Path keys) {
        var server = transport.getServerConfig();
        server.setSsl(true);
        server.setClientAuth(ClientAuth.REQUIRE);
        server.setKeyStoreConfig(store(keys));
        server.setTrustStoreConfig(store(trustKeys));
        var client = transport.getClientConfig();
        client.setSsl(true);
        client.setTrustAll(false);
        client.setHostnameVerification(true);
        client.setKeyStoreConfig(store(keys));
        client.setTrustStoreConfig(store(trustKeys));
    }

    private static Path createKeys(String alias, String member) throws Exception {
        var keys = fixtureDir.resolve(alias + ".p12");
        var certificate = fixtureDir.resolve(alias + ".cer");
        keytool("-genkeypair", "-alias", alias, "-dname", "CN=test-" + alias,
                "-keyalg", "RSA", "-keysize", "2048", "-validity", "7",
                "-ext", "SAN=IP:" + HOST + ",URI:" + identity(member),
                "-ext", "EKU=serverAuth,clientAuth", "-keystore", keys.toString(),
                "-keypass", PASSWORD);
        keytool("-exportcert", "-alias", alias, "-file", certificate.toString(), "-keystore", keys.toString());
        keytool("-importcert", "-alias", alias, "-file", certificate.toString(), "-keystore", trustKeys.toString());
        return keys;
    }

    private static void keytool(String... arguments) throws Exception {
        var executable = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        var command = new ArrayList<>(List.of(executable, "-noprompt", "-storetype", STORE_TYPE, "-storepass", PASSWORD));
        command.addAll(List.of(arguments));
        var output = fixtureDir.resolve("keytool.log");
        var process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(output.toFile())).start();
        try {
            assertTrue(process.waitFor(10, SECONDS), "local keytool must terminate");
            assertEquals(0, process.exitValue(), "local keytool must succeed");
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }

    private static KeyStoreConfig store(Path path) {
        return new PfxConfig().setKeySotoreFile(path).setPassword(PASSWORD);
    }

    private static String identity(String member) {
        return "urn:approok:cluster:" + CLUSTER + ":member:" + member;
    }

    private record TlsPair(MemorySocket client, MemorySocket server) implements AutoCloseable {
        @Override public void close() {
            server.closeEmbedded();
            client.closeEmbedded();
        }
    }

    private static final class MemorySocket extends TCPMessageSocket {
        private final EmbeddedChannel state;

        MemorySocket(EmbeddedChannel state) throws SocketException {
            super(null, new NoNetworkChannel());
            this.state = state;
        }

        @Override public ByteBufAllocator alloc() { return state.alloc(); }
        @Override public ChannelPipeline pipeline() { return state.pipeline(); }
        @Override public EventLoop eventLoop() { return state.eventLoop(); }
        @Override public boolean isActive() { return state != null && state.isActive(); }
        @Override public boolean isOpen() { return state != null && state.isOpen(); }
        @Override public ChannelFuture closeFuture() { return state.closeFuture(); }
        @Override public ChannelFuture close() { return state.close(); }

        void closeEmbedded() { state.finishAndReleaseAll(); }
    }

    private static final class NoNetworkChannel extends SocketChannel {
        private final Socket options = new Socket((SocketImpl) null) {
            @Override public void setTcpNoDelay(boolean enabled) {}
        };

        NoNetworkChannel() throws SocketException {
            super(SelectorProvider.provider());
        }

        @Override public Socket socket() { return options; }
        @Override protected void implCloseSelectableChannel() {}
        @Override protected void implConfigureBlocking(boolean blocking) {}
        @Override public Set<SocketOption<?>> supportedOptions() { return Set.of(); }
        @Override public boolean isConnected() { return false; }
        @Override public boolean isConnectionPending() { return false; }
        @Override public java.net.SocketAddress getRemoteAddress() { return null; }
        @Override public java.net.SocketAddress getLocalAddress() { return null; }
        @Override public SocketChannel bind(java.net.SocketAddress address) { throw unexpectedIo(); }
        @Override public boolean connect(java.net.SocketAddress address) { throw unexpectedIo(); }
        @Override public boolean finishConnect() { throw unexpectedIo(); }
        @Override public SocketChannel shutdownInput() { throw unexpectedIo(); }
        @Override public SocketChannel shutdownOutput() { throw unexpectedIo(); }
        @Override public <T> SocketChannel setOption(SocketOption<T> name, T value) { throw unexpectedIo(); }
        @Override public <T> T getOption(SocketOption<T> name) { throw unexpectedIo(); }
        @Override public int read(ByteBuffer buffer) { throw unexpectedIo(); }
        @Override public int write(ByteBuffer buffer) { throw unexpectedIo(); }
        @Override public long read(ByteBuffer[] buffers, int offset, int count) { throw unexpectedIo(); }
        @Override public long write(ByteBuffer[] buffers, int offset, int count) { throw unexpectedIo(); }

        private static AssertionError unexpectedIo() {
            return new AssertionError("The in-memory transport attempted network I/O");
        }
    }
}
