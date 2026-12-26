package com.approok.web.http.discoveryV2;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.web.config.HttpDiscoveryServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.netty.handler.ssl.ClientAuth;
import io.netty.handler.ssl.SslHandler;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import javax.net.ssl.SSLSocket;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class HttpClusterTlsTest {
    private static final String HOST = "127.0.0.1";
    @TempDir Path directory;

    @Test
    void productionRejectsPlainHttpBeforeBindingNodeTcp() throws Exception {
        try (var node = new Node(SecurityProfile.PRODUCTION, server())) {
            node.assertRejected();
        }
    }

    @Test
    void developmentRejectsNonLoopbackTargetsAndWildcardListenersBeforeBind() throws Exception {
        for (String host : new String[]{"192.0.2.1", "localhost.example", "0.0.0.0"}) {
            try (var node = new Node(SecurityProfile.DEVELOPMENT, client("http://" + host + ":8381/dsc"))) {
                node.assertRejected();
            }
        }
        var wildcard = server();
        wildcard.getHttpDiscoveryServerConfig().setHost("0.0.0.0");
        try (var node = new Node(SecurityProfile.DEVELOPMENT, wildcard)) {
            node.assertRejected();
        }
    }

    @Test
    void productionChecksHttpSettingsAndLocalMemberBeforeBindingNodeTcp() throws Exception {
        var tls = new LocalClusterTls(directory);
        var optional = server();
        optional.getHttpDiscoveryServerConfig().setClientAuth(ClientAuth.OPTIONAL);
        try (var node = new Node(SecurityProfile.PRODUCTION, optional)) {
            node.secure(tls, tls.coordinator);
            node.assertRejected();
        }
        var mismatch = server();
        mismatch.getHttpDiscoveryServerConfig().setKeyStoreConfig(tls.settings(tls.member).getKeyStoreConfig());
        try (var node = new Node(SecurityProfile.PRODUCTION, mismatch)) {
            node.secure(tls, tls.coordinator);
            node.assertRejected();
        }
        var trustAll = client("https://localhost:8381/dsc");
        trustAll.setTrustAll(true);
        try (var node = new Node(SecurityProfile.PRODUCTION, trustAll)) {
            node.secure(tls, tls.member);
            node.assertRejected();
        }
        try (var node = new Node(SecurityProfile.PRODUCTION, client("http://127.0.0.1:8381/dsc"))) {
            node.secure(tls, tls.member);
            node.assertRejected();
        }
        try (var node = new Node(SecurityProfile.PRODUCTION, server())) {
            node.secure(tls, tls.coordinator);
            node.cluster.setClusterId(UUID.randomUUID().toString());
            node.assertRejected();
        }
    }

    @Test
    void productionJoinsOverHttpsWithTheSameMemberOnNodeTcp() throws Exception {
        var tls = new LocalClusterTls(directory);
        try (var coordinator = new Node(SecurityProfile.PRODUCTION, server())) {
            coordinator.secure(tls, tls.coordinator);
            coordinator.start();
            int port = coordinator.discovery().getHttpServer().getConfig().getPort();
            assertTrue(port > 0);
            try (var member = new Node(SecurityProfile.PRODUCTION, client("https://localhost:" + port + "/dsc"))) {
                member.secure(tls, tls.member);
                member.start();
                assertTrue(member.discovery().getHttpDiscoveryClient().getHttpClientConfig().isHostnameVerification());
                var channel = coordinator.app.cluster().getNodeById(member.app.id()).getComSocket();
                assertNotNull(channel);
                assertTrue(channel.isActive());
                var handler = channel.pipeline().get(SslHandler.class);
                assertTrue(handler.handshakeFuture().isSuccess());
                assertEquals("CN=member", handler.engine().getSession().getPeerPrincipal().getName());
                assertEquals("CN=coordinator", handler.engine().getSession().getLocalPrincipal().getName());
            }
        }
    }

    @Test
    void discoveryClientSendsNoRequestWhenTheServerDoesNotAuthenticateClients() throws Exception {
        var tls = new LocalClusterTls(directory);
        var factory = tls.client(tls.coordinator).getServerSocketFactory();
        try (var listener = factory.createServerSocket(0, 1, java.net.InetAddress.getByName(HOST))) {
            listener.setSoTimeout(8_000);
            var firstByte = new CompletableFuture<Integer>();
            Thread.ofVirtual().start(() -> {
                try (var connection = (SSLSocket) listener.accept()) {
                    connection.setSoTimeout(4_000);
                    connection.startHandshake();
                    firstByte.complete(connection.getInputStream().read());
                } catch (Exception failure) {
                    firstByte.completeExceptionally(failure);
                }
            });
            var endpoint = client("https://" + HOST + ":" + listener.getLocalPort() + "/dsc");
            try (var node = new Node(SecurityProfile.PRODUCTION, endpoint)) {
                node.secure(tls, tls.member);
                var rejection = assertThrows(ExecutionException.class, node::start);
                assertInstanceOf(javax.net.ssl.SSLPeerUnverifiedException.class, rejection.getCause());
                assertEquals(-1, firstByte.get(10, SECONDS));
                int port = node.cluster.getCommunicationSpiConfig().getLocalAddress().port();
                try (var released = new java.net.ServerSocket(port, 1, java.net.InetAddress.getByName(HOST))) {
                    assertEquals(port, released.getLocalPort());
                }
            }
        }
    }

    @Test
    void productionAcceptsOnlyAuthenticatedMembersOfThisCluster() throws Exception {
        var tls = new LocalClusterTls(directory);
        var foreign = tls.identity("other-cluster", UUID.randomUUID().toString());
        try (var coordinator = new Node(SecurityProfile.PRODUCTION, server())) {
            coordinator.secure(tls, tls.coordinator);
            coordinator.start();
            int port = coordinator.discovery().getHttpServer().getConfig().getPort();
            var request = HttpRequest.newBuilder(URI.create("https://" + HOST + ":" + port + "/dsc/discoveryRequest"))
                    .timeout(Duration.ofSeconds(4)).POST(HttpRequest.BodyPublishers.ofString("{\"clusterName\":\"local-test\"}"))
                    .build();
            try (var valid = HttpClient.newBuilder().sslContext(tls.client(tls.member)).build()) {
                assertEquals(200, valid.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            for (Path identity : new Path[]{null, foreign, tls.coordinator}) {
                var context = tls.client(identity);
                try (var client = HttpClient.newBuilder().sslContext(context).build()) {
                    var failure = assertThrows(IOException.class,
                            () -> client.send(request, HttpResponse.BodyHandlers.discarding()));
                    assertFalse(failure instanceof java.net.http.HttpTimeoutException);
                }
                int tcpPort = coordinator.app.cluster().getCommunicationSpi().getLocalAddress().port();
                try (var socket = (SSLSocket) context.getSocketFactory().createSocket(HOST, tcpPort)) {
                    socket.setSoTimeout(4_000);
                    try {
                        socket.startHandshake();
                        assertEquals(-1, socket.getInputStream().read());
                    } catch (javax.net.ssl.SSLException | java.net.SocketException rejected) {
                        // A missing certificate fails the handshake. A rejected URI can close after TLS.
                    }
                }
            }
            assertEquals(1, coordinator.app.cluster().getNodes().size());
        }
    }

    private DiscoveryConfig client(String url) {
        var config = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
        config.setDiscoveryServerAddress(url);
        config.setReconnectAttempts(0);
        return config;
    }

    private DiscoveryConfig server() {
        var listener = new HttpDiscoveryServerConfig().setHost(HOST).setPort(0);
        listener.setWorkerThreads(1);
        return new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP).setHttpDiscoveryServerConfig(listener);
    }

    private final class Node implements AutoCloseable {
        final EventBusApplication app;
        final ClusterConfig cluster;
        boolean started;

        Node(SecurityProfile profile, DiscoveryConfig discovery) throws Exception {
            var runtime = AppRookConfig.defaultConfig();
            runtime.setSecurityProfile(profile);
            runtime.setContextThreadCount(1);
            runtime.setWorkerThreadCount(1);
            runtime.setCachePersistenceDirectory(directory.resolve(UUID.randomUUID().toString()).toString());
            int port;
            try (var probe = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName(HOST))) {
                port = probe.getLocalPort();
            }
            var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port, HOST));
            communication.getServerConfig().setWorkerThreads(1);
            cluster = new ClusterConfig("local-test").setCommunicationSpiConfig(communication).setDiscoverySpiConfig(discovery);
            app = new EventBusApplication("local", runtime);
            app.setClusterConfig(cluster);
        }

        void secure(LocalClusterTls tls, Path identity) {
            cluster.setClusterId(tls.clusterId).setSslConfiguration(tls.settings(identity));
        }

        HttpDiscoveryV2 discovery() {
            return (HttpDiscoveryV2) app.cluster().getDiscoverySpi();
        }

        void start() throws Exception {
            var result = new CompletableFuture<Void>();
            app.deploy(deployment -> {
                if (deployment.succeeded()) result.complete(null);
                else result.completeExceptionally(deployment.cause());
            });
            result.get(15, SECONDS);
            started = true;
        }

        void assertRejected() {
            var rejected = assertThrows(ExecutionException.class, this::start);
            assertInstanceOf(IllegalArgumentException.class, rejected.getCause());
            assertTrue(app.tcpServerDiagnostics().sample(app.id(), null).listeners().isEmpty());
        }

        @Override public void close() throws Exception {
            try {
                if (started) {
                    var stopped = new CompletableFuture<Void>();
                    app.stopApplication(result -> {
                        if (result.succeeded()) stopped.complete(null);
                        else stopped.completeExceptionally(result.cause());
                    });
                    stopped.get(15, SECONDS);
                }
            } finally {
                app.getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
                app.getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
            }
        }
    }
}
