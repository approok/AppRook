package com.approok.core.cluster.discovery;

import com.approok.core.Context;
import com.approok.core.SslConfig;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.tcp.NetworkClientConfig;
import com.approok.core.socket.tcp.TCPClient;
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.PfxConfig;
import com.approok.core.tls.SSLContextHelper;
import com.approok.core.type.DiscoveryType;
import io.netty.buffer.ByteBufAllocator;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslHandler;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.TrustManagerFactory;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@Timeout(30)
class TcpTransportInMemoryTlsTest {
    private static final String HOST = "127.0.0.1";
    private static final String CLUSTER = "44a2a29a-ff09-4050-9c06-a4da62bdb948";
    private static final String OTHER_CLUSTER = "8b166a89-6ae0-40cf-a1d4-49fef5117b73";
    private static final String CLIENT = "37bef3a2-77a4-493d-8d35-62103ce80d55";
    private static final String SERVER = "a2d0a67f-4b71-4df9-912e-e837fa4d890d";
    private static final String PASSWORD = "test-only";
    private static final String STORE = "PKCS12";

    @TempDir
    static Path fixtures;
    private static Path clientStore;
    private static Path serverStore;
    private static Path trustStore;

    @BeforeAll
    static void createLocalCertificates() throws Exception {
        clientStore = createIdentity("client", CLIENT);
        serverStore = createIdentity("server", SERVER);
        trustStore = fixtures.resolve("trust.p12");
        for (var alias : new String[] {"client", "server"}) {
            var cert = fixtures.resolve(alias + ".cer");
            var keys = fixtures.resolve(alias + ".p12");
            keytool("-exportcert", "-alias", alias, "-file", cert.toString(),
                    "-keystore", keys.toString(), "-storetype", STORE, "-storepass", PASSWORD);
            keytool("-importcert", "-noprompt", "-alias", alias, "-file", cert.toString(),
                    "-keystore", trustStore.toString(), "-storetype", STORE, "-storepass", PASSWORD);
        }
    }

    @Test
    void nodeTcpVerifiesTheConfiguredEndpointAndBothOrdinaryMemberIdentities() throws Exception {
        var address = SocketAddress.inetSocketAddress(0, HOST);
        var node = new CommunicationSpiConfig(address).setRequirePeerAuthentication(true);
        verifyTls(node);
    }

    @Test
    void tcpDiscoveryVerifiesTheConfiguredEndpointAndBothOrdinaryMemberIdentities() throws Exception {
        var address = SocketAddress.inetSocketAddress(0, HOST);
        var discovery = new DiscoveryConfig(address).setDiscoveryType(DiscoveryType.TCP);
        verifyTls(discovery);
    }

    @Test
    void nodeTcpRejectsAnUnmatchedReferenceNameInMemory() throws Exception {
        var node = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(0, HOST))
                .setRequirePeerAuthentication(true);
        verifyTls(node, "localhost", false);
    }

    @Test
    void tcpDiscoveryRejectsAnUnmatchedReferenceNameInMemory() throws Exception {
        var discovery = new DiscoveryConfig(SocketAddress.inetSocketAddress(0, HOST))
                .setDiscoveryType(DiscoveryType.TCP);
        verifyTls(discovery, "localhost", false);
    }

    @Test
    void localMemberSelectionRequiresTheSameIdentityInTheNodeTcpSettings() throws Exception {
        try (var owner = new LocalContext()) {
            var discovery = newDiscovery(owner);
            var server = owner.cluster().getCommunicationSpi().getConfig().getServerConfig();
            server.setKeyStoreConfig(store(serverStore));
            assertLocalIdentityMismatch(discovery);
            server.setKeyStoreConfig(store(clientStore));
            complete(discovery::resetCommPort);
        }
    }

    @Test
    void localMemberSelectionRequiresTheSameIdentityInTheTcpDiscoverySettings() throws Exception {
        try (var owner = new LocalContext()) {
            var discovery = newDiscovery(owner);
            var client = discovery.getConfig().getClientConfig();
            client.setKeyStoreConfig(store(serverStore));
            assertLocalIdentityMismatch(discovery);
            client.setKeyStoreConfig(store(clientStore));
            complete(discovery::resetCommPort);
        }
    }

    @Test
    void ordinaryDiscoveryStopClosesThePendingTlsAttemptAndAllowsASeparateCleanStartup() throws Exception {
        try (var owner = new LocalContext(); var seedContext = new LocalContext()) {
            var discovery = newDiscovery(owner);
            complete(discovery::resetCommPort);
            var seedConfig = new DiscoveryConfig(SocketAddress.inetSocketAddress(0, HOST));
            configureTls(seedConfig, serverStore);
            var seed = new TCPServer(seedContext, seedConfig.getServerConfig(),
                    new NioEventLoopGroup(1), TCPServer.Kind.CLUSTER_DISCOVERY);
            var received = new CompletableFuture<TCPMessageSocket>();
            seed.onClientConnected(socket -> socket.handler(message -> received.complete(socket)));

            try {
                complete(seed::listen);
                var bound = seedContext.tcpServerDiagnostics().sample("seed", null)
                        .listeners().getFirst().boundAddress();
                assertEquals(HOST, bound.host());
                var address = SocketAddress.inetSocketAddress(bound.port(), HOST);
                var settings = discovery.getConfig().getClientConfig();
                var clientGroup = discovery.discoveryClientGroup();
                var attempt = discovery.discoveryRemoteServer(discovery.discoveryTcpClient(address, settings));
                var completed = new CompletableFuture<Throwable>();
                var completions = new AtomicInteger();
                attempt.onComplete(result -> {
                    completions.incrementAndGet();
                    completed.complete(result.cause());
                });

                var socket = received.get(8, SECONDS);
                assertTrue(socket.pipeline().get(SslHandler.class).handshakeFuture().isSuccess());
                assertTrue(discovery.mDiscoveryRequests.containsKey(address));
                var scheduled = owner.scheduled.get(5, SECONDS);
                complete(discovery::stop);
                assertNotNull(completed.get(5, SECONDS), "the pending request must finish with a failure");
                assertEquals(1, completions.get());
                assertEquals(scheduled, owner.cancelled.get(5, SECONDS));
                assertTrue(socket.closeFuture().await(5, SECONDS), "the accepted connection must close");
                assertTrue(clientGroup.terminationFuture().isSuccess(), "the outgoing client group must terminate");
                assertTrue(discovery.mDiscoveryRequests.isEmpty());
                assertTrue(owner.cluster().getNodes().isEmpty(), "the pending request must not publish a member");
                assertTrue(owner.cluster().getCommunicationSpi().getCommClients().isEmpty(),
                        "the pending request must not publish a Node TCP route");
            } finally {
                try {
                    complete(discovery::stop);
                } finally {
                    seed.stop();
                    assertTrue(seed.getEventLoopGroup().terminationFuture().await(5, SECONDS));
                }
            }
        }

        try (var owner = new LocalContext()) {
            var ready = newDiscovery(owner);
            try {
                complete(ready::resetCommPort);
                complete(ready::start);
                var listener = owner.tcpServerDiagnostics().sample("fresh", null).listeners().getFirst();
                assertEquals(HOST, listener.boundAddress().host());
                assertTrue(listener.boundAddress().port() > 0);
            } finally {
                complete(ready::stop);
            }
        }
    }

    @Test
    void serviceRestartClearsThePendingTlsRequestAndTheRunningApplicationCanJoin() throws Exception {
        try (var joining = new RunningMember("joining", clientStore, 0); var seed = waitingTlsService()) {
            joining.start();
            var discovery = (TCPDiscovery) joining.app.cluster().getDiscoverySpi();
            int discoveryPort = seed.getLocalPort();
            var address = SocketAddress.inetSocketAddress(discoveryPort, HOST);
            var settings = discoveryClientSettings(discovery);
            settings.setConnectTimeout(4_137);
            settings.setSocketTimeout(15_000);
            var client = discovery.discoveryTcpClient(address, settings);
            var attempt = discovery.discoveryRemoteServer(client);
            var terminal = new CompletableFuture<Throwable>();
            var completions = new AtomicInteger();
            attempt.onComplete(result -> {
                completions.incrementAndGet();
                terminal.complete(result.cause());
            });

            // The test service was ready to accept TCP but has not started its TLS handshake.
            var local = awaitClientTlsChannel(client);
            var tls = local.pipeline().get(SslHandler.class);
            try (var remote = seed.accept()) {
                assertFalse(tls.handshakeFuture().isDone(), "TLS must still be pending when the service stops");
                assertTrue(discovery.mDiscoveryRequests.containsKey(address));
                long timerId = joining.app.observedTimer.get(5, SECONDS);
                seed.close();
                remote.close();

                assertNotNull(terminal.get(5, SECONDS), "service shutdown must finish the pending attempt");
                assertEquals(1, completions.get());
                assertEquals(timerId, joining.app.observedCancellation.get(5, SECONDS).longValue());
                assertTrue(local.closeFuture().await(5, SECONDS), "the joining application's channel must close");
                assertTrue(tls.handshakeFuture().isDone(), "the original handshake must finish");
                assertFalse(tls.handshakeFuture().isSuccess());
                assertTrue(discovery.mDiscoveryRequests.isEmpty());
                assertTrue(joining.app.cluster().getRemoteNodes().isEmpty());
                assertTrue(joining.app.cluster().getCommunicationSpi().getCommClients().isEmpty());
                assertFalse(joining.app.getContextEventLoopGroup().isShuttingDown());
            }
            try (var restarted = new RunningMember("restarted", serverStore, discoveryPort)) {
                restarted.start();
                var otherId = restarted.app.id();
                var rediscover = discovery.discoveryTcpClient(address,
                        discoveryClientSettings(discovery));
                var joined = new CompletableFuture<TCPClient>();
                discovery.discoveryRemoteServer(rediscover).onComplete(result -> {
                    if (result.succeeded()) joined.complete(result.result());
                    else joined.completeExceptionally(result.cause());
                });
                assertNotNull(joined.get(12, SECONDS));
                assertNotNull(joining.app.cluster().getNodeById(otherId));
                assertNotNull(joining.app.cluster().getCommunicationSpi().getCommClients().get(otherId));

                String topic = "f2.local-restart." + otherId;
                restarted.app.eventBus().consumer(topic, request -> request.replySuccess("ready"));
                var reply = new CompletableFuture<EventBusMessage>();
                joining.app.eventBus().request(topic, "ordinary", reply::complete);
                assertEquals("ready", reply.get(8, SECONDS).getPayload().toString());
            }
        }
    }

    private static SSLServerSocket waitingTlsService() throws Exception {
        var keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(loadStore(serverStore), PASSWORD.toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(loadStore(trustStore));
        var tls = SSLContext.getInstance("TLS");
        tls.init(keys.getKeyManagers(), trust.getTrustManagers(), null);
        var server = (SSLServerSocket) tls.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getByName(HOST));
        server.setNeedClientAuth(true);
        server.setSoTimeout(5_000);
        return server;
    }

    private static KeyStore loadStore(Path path) throws Exception {
        var store = KeyStore.getInstance(STORE);
        try (var input = Files.newInputStream(path)) {
            store.load(input, PASSWORD.toCharArray());
        }
        return store;
    }

    private static io.netty.channel.socket.SocketChannel awaitClientTlsChannel(TCPClient client) throws Exception {
        long deadline = System.nanoTime() + SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            var channel = client.getChannel();
            if (channel != null && channel.pipeline().get(SslHandler.class) != null) return channel;
            Thread.sleep(10);
        }
        throw new AssertionError("the local TLS handler was never installed");
    }

    private static NetworkClientConfig discoveryClientSettings(TCPDiscovery discovery) {
        var settings = new NetworkClientConfig(discovery.getConfig().getClientConfig());
        settings.setHostnameVerification(true);
        settings.setReconnectAttempts(0);
        return settings;
    }

    private static final class RunningMember implements AutoCloseable {
        private final TrackingApplication app;

        private RunningMember(String name, Path identity, int discoveryPort) throws Exception {
            if (discoveryPort == 0) discoveryPort = unusedLoopbackPort();
            var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(unusedLoopbackPort(), HOST))
                    .setMaxInboundFrameBytes(64 * 1024);
            var discovery = new DiscoveryConfig(SocketAddress.inetSocketAddress(discoveryPort, HOST))
                    .setDiscoveryType(DiscoveryType.TCP).setIps(List.of()).setSubnets(List.of());
            var config = new ClusterConfig("offline-tls").setClusterId(CLUSTER)
                    .setCommunicationSpiConfig(communication).setDiscoverySpiConfig(discovery)
                    .setSslConfiguration(SslConfig.create(identity, PASSWORD, STORE, trustStore, PASSWORD, STORE)
                            .setSsl(true));
            var settings = AppRookConfig.defaultConfig();
            settings.setSecurityProfile(SecurityProfile.PRODUCTION);
            settings.setContextThreadCount(1);
            settings.setWorkerThreadCount(1);
            app = new TrackingApplication(name, settings);
            app.setClustered(true);
            app.setClusterConfig(config);
        }

        private static int unusedLoopbackPort() throws Exception {
            try (var reservation = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
                return reservation.getLocalPort();
            }
        }

        private void start() throws Exception {
            TcpTransportInMemoryTlsTest.<EventBusApplication>complete(app::deploy);
        }

        @Override
        public void close() throws Exception {
            try {
                complete(app::stopApplication);
            } finally {
                var context = app.getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
                var worker = app.getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
                assertTrue(context.await(5, SECONDS) && context.isSuccess());
                assertTrue(worker.await(5, SECONDS) && worker.isSuccess());
            }
        }
    }

    private static final class TrackingApplication extends EventBusApplication {
        private final CompletableFuture<Long> observedTimer = new CompletableFuture<>();
        private final CompletableFuture<Long> observedCancellation = new CompletableFuture<>();

        private TrackingApplication(String name, AppRookConfig settings) {
            super(name, settings);
        }

        @Override
        public long timer(Handler<Void> action, long delay) {
            long id = super.timer(action, delay);
            if (delay == 19_137) observedTimer.complete(id);
            return id;
        }

        @Override
        public void cancel(long id) {
            super.cancel(id);
            var observed = observedTimer.getNow(null);
            if (observed != null && observed == id) observedCancellation.complete(id);
        }
    }

    private static TCPDiscovery newDiscovery(LocalContext owner) {
        var address = SocketAddress.inetSocketAddress(0, HOST);
        var discoverySettings = new DiscoveryConfig(address).setDiscoveryType(DiscoveryType.TCP)
                .setIps(List.of()).setSubnets(List.of());
        var nodeSettings = new CommunicationSpiConfig(address).setRequirePeerAuthentication(true);
        configureTls(nodeSettings, clientStore);
        configureTls(discoverySettings, clientStore);
        var cluster = new Cluster();
        cluster.setContext(owner);
        cluster.setName("offline-tls");
        cluster.setNodes(new ConcurrentHashMap<>());
        cluster.setClusterConfig(new ClusterConfig("offline-tls").setClusterId(CLUSTER)
                .setCommunicationSpiConfig(nodeSettings).setDiscoverySpiConfig(discoverySettings));
        cluster.setCommunicationSpi(new CommunicationSpi(owner, cluster, nodeSettings));
        owner.cluster(cluster);
        var discovery = new TCPDiscovery(owner, discoverySettings);
        cluster.setDiscoverySpi(discovery);
        return discovery;
    }

    private static void configureTls(CommunicationSpiConfig transport, Path identity) {
        var server = transport.getServerConfig();
        server.setSsl(true);
        server.setClientAuth(ClientAuth.REQUIRE);
        server.setKeyStoreConfig(store(identity));
        server.setTrustStoreConfig(store(trustStore));

        var client = transport.getClientConfig();
        client.setSsl(true);
        client.setTrustAll(false);
        client.setHostnameVerification(true);
        client.setConnectTimeout(4_000);
        client.setSocketTimeout(15_000);
        client.setKeyStoreConfig(store(identity));
        client.setTrustStoreConfig(store(trustStore));
    }

    private static void assertLocalIdentityMismatch(TCPDiscovery discovery) {
        var rejected = assertThrows(ExecutionException.class, () -> complete(discovery::resetCommPort));
        assertInstanceOf(SSLPeerUnverifiedException.class, rejected.getCause().getCause());
    }

    private static <T> T complete(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var completion = new CompletableFuture<T>();
        operation.accept(result -> {
            if (result.succeeded()) completion.complete(result.result());
            else completion.completeExceptionally(result.cause());
        });
        return completion.get(8, SECONDS);
    }

    private static final class LocalContext extends Context implements AutoCloseable {
        private final CompletableFuture<Long> scheduled = new CompletableFuture<>();
        private final CompletableFuture<Long> cancelled = new CompletableFuture<>();

        private LocalContext() {
            super(AppRookConfig.defaultConfig());
            setClusterName("offline-tls");
        }

        @Override
        public long timer(Handler<Void> action, long delay) {
            long id = super.timer(action, delay);
            scheduled.complete(id);
            return id;
        }

        @Override
        public void cancel(long id) {
            super.cancel(id);
            cancelled.complete(id);
        }

        @Override
        public void close() throws InterruptedException {
            var context = getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
            var worker = getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
            assertTrue(context.await(5, SECONDS) && context.isSuccess());
            assertTrue(worker.await(5, SECONDS) && worker.isSuccess());
        }
    }

    private static void verifyTls(CommunicationSpiConfig transport) throws Exception {
        verifyTls(transport, HOST, true);
    }

    private static void verifyTls(CommunicationSpiConfig transport, String expectedHost, boolean matching)
            throws Exception {
        var server = transport.getServerConfig();
        server.setSsl(true);
        server.setClientAuth(ClientAuth.REQUIRE);
        server.setKeyStoreConfig(store(serverStore));
        server.setTrustStoreConfig(store(trustStore));

        var client = transport.getClientConfig();
        client.setSsl(true);
        client.setTrustAll(false);
        client.setHostnameVerification(true);
        client.setKeyStoreConfig(store(clientStore));
        client.setTrustStoreConfig(store(trustStore));

        var serverTls = SSLContextHelper.create(server).forServer(true).newHandler(UnpooledByteBufAllocator.DEFAULT);
        var serverChannel = new EmbeddedChannel(serverTls);
        var clientChannel = new EmbeddedChannel();
        try {
            var tcp = new TCPClient(null, client, expectedHost, 0);
            tcp.initSslHandler(new TCPMessageSocket() {
                @Override
                public ByteBufAllocator alloc() {
                    return clientChannel.alloc();
                }
            }, clientChannel.pipeline());

            var clientTls = clientChannel.pipeline().get(SslHandler.class);
            assertEquals("HTTPS", clientTls.engine().getSSLParameters().getEndpointIdentificationAlgorithm());
            assertEquals(expectedHost, clientTls.engine().getPeerHost());
            assertTrue(serverTls.engine().getNeedClientAuth());

            try {
                for (int flight = 0; flight < 32
                        && !(clientTls.handshakeFuture().isDone() && serverTls.handshakeFuture().isDone()); flight++) {
                    transfer(clientChannel, serverChannel);
                    transfer(serverChannel, clientChannel);
                }
            } catch (Exception failedFlight) {
                if (matching || !clientTls.handshakeFuture().isDone() || clientTls.handshakeFuture().isSuccess()) {
                    throw failedFlight;
                }
            }

            if (!matching) {
                var rejection = clientTls.handshakeFuture().cause();
                assertNotNull(rejection, "the reference-name check must complete with a failure");
                assertTrue(hasCertificateFailure(rejection), rejection::toString);
                return;
            }

            assertTrue(clientTls.handshakeFuture().isSuccess(), () -> "client TLS: " + clientTls.handshakeFuture().cause());
            assertTrue(serverTls.handshakeFuture().isSuccess(), () -> "server TLS: " + serverTls.handshakeFuture().cause());
            assertEquals(identityUri(SERVER), TcpClusterCertificates.member(
                    clientTls.engine().getSession().getPeerCertificates(), CLUSTER));
            assertEquals(identityUri(CLIENT), TcpClusterCertificates.member(
                    serverTls.engine().getSession().getPeerCertificates(), CLUSTER));

            var ownCertificate = clientTls.engine().getSession().getLocalCertificates();
            var selectedMember = TcpClusterCertificates.member(ownCertificate, CLUSTER);
            assertEquals(identityUri(CLIENT), selectedMember);
            assertNotEquals(identityUri(SERVER), selectedMember);
            assertThrows(SSLPeerUnverifiedException.class,
                    () -> TcpClusterCertificates.member(ownCertificate, OTHER_CLUSTER));

            clientTls.closeOutbound();
            transfer(clientChannel, serverChannel);
            assertTrue(serverTls.sslCloseFuture().isSuccess(), "server accepted the ordinary TLS close");
        } finally {
            clientChannel.finishAndReleaseAll();
            serverChannel.finishAndReleaseAll();
        }
    }

    private static boolean hasCertificateFailure(Throwable failure) {
        for (var cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof CertificateException) return true;
        }
        return false;
    }

    private static void transfer(EmbeddedChannel from, EmbeddedChannel to) {
        from.runPendingTasks();
        Object message;
        while ((message = from.readOutbound()) != null) {
            to.writeInbound(message);
        }
    }

    private static Path createIdentity(String alias, String member) throws Exception {
        var path = fixtures.resolve(alias + ".p12");
        keytool("-genkeypair", "-alias", alias, "-dname", "CN=offline " + alias, "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "7",
                "-ext", "SAN=IP:" + HOST + ",URI:" + identityUri(member),
                "-ext", "EKU=serverAuth,clientAuth", "-keystore", path.toString(), "-storetype", STORE,
                "-storepass", PASSWORD, "-keypass", PASSWORD);
        return path;
    }

    private static String identityUri(String member) {
        return "urn:approok:cluster:" + CLUSTER + ":member:" + member;
    }

    private static KeyStoreConfig store(Path path) {
        return new PfxConfig().setKeySotoreFile(path).setPassword(PASSWORD);
    }

    private static void keytool(String... args) throws Exception {
        var executable = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        var command = new java.util.ArrayList<String>();
        command.add(executable);
        java.util.Collections.addAll(command, args);
        var log = fixtures.resolve("keytool.log");
        var process = new ProcessBuilder(command).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(log.toFile())).start();
        if (!process.waitFor(8, SECONDS)) {
            process.destroyForcibly();
            throw new AssertionError("The local keytool did not finish");
        }
        assertEquals(0, process.exitValue(), () -> "Inspect the temporary keytool log: " + log);
    }
}
