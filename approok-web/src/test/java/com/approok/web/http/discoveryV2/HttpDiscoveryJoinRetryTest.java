package com.approok.web.http.discoveryV2;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.net.ConnectException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLPeerUnverifiedException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.SslConfig;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.tls.JksConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.web.config.HttpDiscoveryServerConfig;
import io.netty.channel.Channel;
import io.netty.handler.ssl.ClientAuth;

class HttpDiscoveryJoinRetryTest {
    static final String HOST = "127.0.0.1";
    @TempDir Path temp;
    private final String clusterId = UUID.randomUUID().toString();
    private enum Scenario { TRANSIENT, NEW_TOKEN, CHANGED_LIST, IDENTITY_FAILURE, RETRIES_DISABLED }
    private final AtomicInteger offers = new AtomicInteger();
    private volatile boolean samePendingJoin;

    private static String newStorePassword() {
        return UUID.randomUUID().toString();
    }

    private final Set<Integer> assignedPorts = new HashSet<>();

    private final class Identity {
        final String name;
        final Path key, trust;
        final String keyPassword = newStorePassword();
        final String trustPassword = newStorePassword();

        Identity(String name) throws Exception {
            this.name = name;
            key = temp.resolve(name + ".jks");
            trust = temp.resolve(name + "-trust.jks");
            String exe = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
            String uri = "urn:approok:cluster:" + clusterId + ":member:" + UUID.randomUUID();
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", exe).toString(),
                    "-genkeypair", "-keyalg", "RSA", "-keysize", "2048", "-alias", "node",
                    "-dname", "CN=" + name, "-ext", "SAN=ip:" + HOST + ",uri:" + uri,
                    "-validity", "1", "-storetype", "JKS", "-keystore", key.toString(),
                    "-storepass:env", "LOCAL_JOIN_TEST", "-keypass:env", "LOCAL_JOIN_TEST", "-noprompt")
                    .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
            builder.environment().put("LOCAL_JOIN_TEST", keyPassword);
            var process = builder.start();
            try {
                assertTrue(process.waitFor(20, SECONDS));
                assertEquals(0, process.exitValue());
            } finally {
                if (process.isAlive()) process.destroyForcibly().waitFor(5, SECONDS);
            }
        }

        void trust(Identity... peers) throws Exception {
            var own = KeyStore.getInstance("JKS");
            own.load(null, null);
            for (var peer : peers) {
                var keys = KeyStore.getInstance(peer.key.toFile(), peer.keyPassword.toCharArray());
                own.setCertificateEntry(peer.name, keys.getCertificate("node"));
            }
            try (var stream = Files.newOutputStream(trust)) { own.store(stream, trustPassword.toCharArray()); }
        }
    }

    private int port() throws Exception {
        for (int i = 0; i < 20; i++) {
            try (var listener = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
                if (assignedPorts.add(listener.getLocalPort())) return listener.getLocalPort();
            }
        }
        throw new IllegalStateException("No distinct loopback port available");
    }

    private EventBusApplication application(Identity identity, int https, AtomicInteger connections,
            Scenario scenario) throws Exception {
        boolean server = identity.name.equals("owner");
        var runtime = AppRookConfig.defaultConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        runtime.setSecurityProfile(SecurityProfile.PRODUCTION);
        runtime.setCachePersistenceDirectory(temp.resolve(identity.name + "-cache").toString());
        var ssl = SslConfig.create(identity.key, identity.keyPassword, "JKS", identity.trust, identity.trustPassword, "JKS");
        ssl.setSsl(true);
        ssl.setKeyStoreAlias("node");
        var dc = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
        dc.setDiscoveryServerAddress("https://" + HOST + ":" + https + "/dsc");
        dc.setSsl(true);
        dc.setRequirePeerAuthentication(true);
        dc.setReconnectAttempts(scenario == Scenario.RETRIES_DISABLED ? 0 : 1);
        dc.setReconnectInterval(100);
        var client = dc.getClientConfig();
        client.setSsl(true);
        client.setHostnameVerification(true);
        client.setTrustAll(false);
        dc.setHttpDiscoveryClientConfig(client);
        if (server) {
            var listener = new HttpDiscoveryServerConfig().setHost(HOST).setPort(https);
            listener.setRootPath("/dsc");
            listener.setWorkerThreads(1);
            listener.setJoinTimeoutMillis(6000);
            listener.setSslConfiguration(ssl);
            listener.setSsl(true);
            listener.setClientAuth(ClientAuth.REQUIRE);
            listener.setKeyStoreConfig(new JksConfig().setKeySotoreFile(identity.key).setPassword(identity.keyPassword));
            listener.setTrustStoreConfig(new JksConfig().setKeySotoreFile(identity.trust).setPassword(identity.trustPassword));
            dc.setHttpDiscoveryServerConfig(listener);
        }
        var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port(), HOST));
        communication.setRequirePeerAuthentication(true);
        communication.setSsl(true);
        communication.setHostnameVerification(true);
        communication.setTrustAll(false);
        communication.setClientAuth(ClientAuth.REQUIRE);
        communication.getServerConfig().setWorkerThreads(1);
        var app = new EventBusApplication(identity.name, runtime) {
            @Override public void initAttributes(Map<String, Object> attributes) {
                super.initAttributes(attributes);
                if (identity.name.equals("existing")) {
                    cluster().setDiscoverySpi(new HttpDiscoveryV2(this, dc) {
                        @Override public synchronized boolean trackDirectJoinSocket(String id, TCPMessageSocket socket) {
                            boolean tracked = super.trackDirectJoinSocket(id, socket);
                            if (tracked) pending = socket;
                            return tracked;
                        }

                        @Override public void processJoinRequest(AbstractInteractMessage message) {
                            if (pending == null || !held.complete(pending)) {
                                super.processJoinRequest(message);
                                return;
                            }
                            // Keep the event loop available while the final notification is in flight.
                            var loop = message.getSocket().eventLoop();
                            release.thenRunAsync(() -> super.processJoinRequest(message), loop)
                                    .whenComplete((v, error) -> {
                                        if (error == null) processed.complete(null);
                                        else processed.completeExceptionally(error);
                                    });
                        }
                    });
                } else if (connections == null && !server) {
                    cluster().setDiscoverySpi(new HttpDiscoveryV2(this, dc));
                } else if (server) {
                    cluster().setDiscoverySpi(new HttpDiscoveryV2(this, dc) {
                        private String original;

                        @Override synchronized JsonObject acceptJoinRequest(JsonObject entry, Channel channel) throws Exception {
                            var response = super.acceptJoinRequest(entry, channel);
                            if (offers.incrementAndGet() == 1) {
                                original = response.getString("token");
                            } else {
                                samePendingJoin = original.equals(response.getString("token"));
                                if (scenario == Scenario.NEW_TOKEN) response.put("token", UUID.randomUUID().toString());
                                if (scenario == Scenario.CHANGED_LIST)
                                    response.getJsonArray("members").getJsonObject(0).put("name", "changed");
                            }
                            return response;
                        }
                    });
                } else {
                    cluster().setDiscoverySpi(new HttpDiscoveryV2(this, dc) {
                        @Override void connectMeshPeer(ClusterNode peer, boolean coordinator,
                                Handler<AsyncResult<TCPMessageSocket>> completion) {
                            if (coordinator && connections.incrementAndGet() == 1) {
                                completion.handle(Future.failedFuture(scenario == Scenario.IDENTITY_FAILURE
                                        ? new SSLPeerUnverifiedException("synthetic identity failure")
                                        : new ConnectException("synthetic connection failure")));
                                return;
                            }
                            super.connectMeshPeer(peer, coordinator, completion);
                        }
                    });
                }
            }
        };
        app.setClusterConfig(new ClusterConfig("retry").setClusterId(clusterId).setSslConfiguration(ssl)
                .setCommunicationSpiConfig(communication).setDiscoverySpiConfig(dc));
        app.setEventBusConfig(new EventBusConfig());
        return app;
    }

    private static CompletableFuture<AsyncResult<EventBusApplication>> start(EventBusApplication app) {
        var done = new CompletableFuture<AsyncResult<EventBusApplication>>();
        app.<EventBusApplication>deploy(done::complete);
        return done;
    }

    private static AsyncResult<EventBusApplication> deploy(EventBusApplication app) throws Exception {
        return start(app).get(25, SECONDS);
    }

    private static void close(EventBusApplication app) throws Exception {
        try {
            var done = new CompletableFuture<AsyncResult<Void>>();
            app.stopApplication(done::complete);
            assertTrue(done.get(10, SECONDS).succeeded());
        } finally {
            app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
        }
    }

    private volatile TCPMessageSocket pending;
    private final CompletableFuture<TCPMessageSocket> held = new CompletableFuture<>();
    private final CompletableFuture<Void> release = new CompletableFuture<>();
    private final CompletableFuture<Void> processed = new CompletableFuture<>();

    private enum Notice { DELAYED, DISCONNECTED, TIMED_OUT }

    @Test void waitsForExistingMemberBeforePublishingJoin() throws Exception {
        checkFinalNotice(Notice.DELAYED);
    }

    @Test void rejectsJoinWhenPendingDirectLinkCloses() throws Exception {
        checkFinalNotice(Notice.DISCONNECTED);
    }

    @Test void expiredJoinCannotBeRestoredByLateNotification() throws Exception {
        checkFinalNotice(Notice.TIMED_OUT);
    }

    private void checkFinalNotice(Notice notice) throws Exception {
        var owner = new Identity("owner");
        var existing = new Identity("existing");
        var joiner = new Identity("joiner");
        owner.trust(existing, joiner);
        existing.trust(owner, joiner);
        joiner.trust(owner, existing);
        int https = port();
        var server = application(owner, https, null, Scenario.RETRIES_DISABLED);
        try {
            var ready = deploy(server);
            if (ready.failed()) fail("Coordinator not ready", ready.cause());
            var peer = application(existing, https, null, Scenario.RETRIES_DISABLED);
            try {
                var admitted = deploy(peer);
                if (admitted.failed()) fail("First member not ready", admitted.cause());
                var client = application(joiner, https, null, Scenario.RETRIES_DISABLED);
                try {
                    var ownerDiscovery = (HttpDiscoveryV2) server.cluster().getDiscoverySpi();
                    var result = start(client);
                    var direct = held.get(15, SECONDS);
                    assertEquals(client.id(), direct.clusterPeerId());
                    assertTrue(direct.isActive());
                    assertNull(peer.cluster().getNodeById(client.id()));
                    if (notice == Notice.DISCONNECTED) {
                        direct.close().get(3, SECONDS);
                    } else {
                        // The admission window is longer than the normal one-second TCP request timeout.
                        assertThrows(TimeoutException.class, () -> result.get(1200, MILLISECONDS));
                        assertTrue(direct.isActive());
                        if (notice == Notice.TIMED_OUT) {
                            assertTrue(result.get(20, SECONDS).failed());
                            awaitRemoval(server, client);
                        }
                    }
                    assertEquals(2, ownerDiscovery.generateJoinRequest().size());
                    release.complete(null);
                    processed.get(5, SECONDS);
                    var outcome = result.get(20, SECONDS);
                    if (notice == Notice.DELAYED) {
                        if (outcome.failed()) fail("Delayed join failed", outcome.cause());
                        assertEquals(3, ownerDiscovery.generateJoinRequest().size());
                        assertSame(direct, peer.cluster().getNodeById(client.id()).getComSocket());
                    } else {
                        assertTrue(outcome.failed());
                        awaitRemoval(server, client);
                        assertNull(peer.cluster().getNodeById(client.id()));
                        assertEquals(2, ownerDiscovery.generateJoinRequest().size());
                    }
                    assertTrue(peer.cluster().getNodeById(server.id()).getComSocket().isActive());
                } finally {
                    release.complete(null);
                    close(client);
                }
            } finally { close(peer); }
        } finally { close(server); }
    }

    private static void awaitRemoval(EventBusApplication server, EventBusApplication client) throws Exception {
        long deadline = System.nanoTime() + SECONDS.toNanos(8);
        while (server.cluster().getNodeById(client.id()) != null && System.nanoTime() < deadline) {
            Thread.sleep(25);
        }
        assertNull(server.cluster().getNodeById(client.id()));
    }

    @Test void transientFailureBeforeCoordinatorSocketRetriesSamePendingJoin() throws Exception {
        checkJoin(Scenario.TRANSIENT);
    }

    @Test void aDifferentTokenCannotReuseTheInstalledGeneration() throws Exception {
        checkJoin(Scenario.NEW_TOKEN);
    }

    @Test void aChangedOfferCannotReuseTheInstalledGeneration() throws Exception {
        checkJoin(Scenario.CHANGED_LIST);
    }

    @Test void aPeerIdentityFailureDoesNotEnableResumption() throws Exception {
        checkJoin(Scenario.IDENTITY_FAILURE);
    }

    @Test void noRetryWhenTheConfiguredLimitIsZero() throws Exception {
        checkJoin(Scenario.RETRIES_DISABLED);
    }

    private void checkJoin(Scenario scenario) throws Exception {
        var owner = new Identity("owner");
        var joiner = new Identity("joiner");
        owner.trust(joiner);
        joiner.trust(owner);
        int https = port();
        var connections = new AtomicInteger();
        var server = application(owner, https, null, scenario);
        try {
            var started = deploy(server);
            if (started.failed()) fail("Coordinator not ready", started.cause());
            var client = application(joiner, https, connections, scenario);
            try {
                var joined = deploy(client);
                if (scenario == Scenario.RETRIES_DISABLED) {
                    assertEquals(1, offers.get());
                    assertEquals(1, connections.get());
                    assertInstanceOf(ConnectException.class, joined.cause());
                    return;
                }
                assertEquals(2, offers.get());
                assertTrue(samePendingJoin);
                if (scenario != Scenario.TRANSIENT) {
                    assertEquals(1, connections.get());
                    assertInstanceOf(SSLPeerUnverifiedException.class, joined.cause());
                    assertNull(client.cluster().getNodeById(server.id()));
                    return;
                }
                if (joined.failed()) fail("join failed after " + connections.get() + " connection attempt(s)", joined.cause());
                assertEquals(2, connections.get());
                assertTrue(client.cluster().getNodeById(server.id()).getComSocket().isActive());
                assertTrue(server.cluster().getNodeById(client.id()).getComSocket().isActive());
                assertEquals(2, server.cluster().getAllNodes().size());
            } finally { close(client); }
        } finally { close(server); }
    }
}
