package com.approok.app;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.testkit.WilabsClusterTestLauncher;
import com.approok.web.config.HttpDiscoveryServerConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class DiscoveryLifecycleIT {

    private static final String HOST = "127.0.0.1";
    @TempDir Path storage;

    @Test void tcpStopsBothListenersAndRemovesThePeerBeforeItsPortsAreReused() throws Exception {
        String cluster = "tcp-lifecycle-" + UUID.randomUUID();
        int seedPort = freePort(), peerPort = freePort(), peerCommunication = freePort();
        try (var seed = start(cluster, "seed", tcp(seedPort, List.of()), freePort())) {
            for (int run = 0; run < 3; run++) {
                String peerId;
                var callbackCount = new AtomicInteger();
                try (var peer = start(cluster, "peer", tcp(peerPort, List.of(HOST + ":" + seedPort)), peerCommunication)) {
                    peerId = peer.app.id();
                    assertNotNull(peer.app.cluster().getNodeById(seed.app.id()));
                    var outbound = seed.app.cluster().getNodeById(peerId).getComSocket();
                    assertNotNull(outbound);
                    seed.app.cluster().getCommunicationSpi().onClientClosed(socket -> {
                        if (socket == outbound) callbackCount.incrementAndGet();
                    });
                }
                await(() -> seed.app.cluster().getNodeById(peerId) == null, "TCP peer remained after shutdown");
                assertEquals(1, callbackCount.get(), "TCP outgoing socket close must notify the registered observer exactly once");
                assertCanBind(peerPort);
                assertCanBind(peerCommunication);
            }
        }
        assertCanBind(seedPort);
    }

    @Test void nodesRecoverAtTheSameHttpAddressAndRebuildOnlyLiveConsumerRecords() throws Exception {
        String cluster = "http-lifecycle-" + UUID.randomUUID();
        int coordinatorPort = freePort(), coordinatorComm = freePort(), publisherComm = freePort();
        String serving = "lifecycle.serving", withdrawn = "lifecycle.withdrawn", closed = "lifecycle.closed";
        try (var first = start(cluster, "first-coordinator", coordinator(coordinatorPort), coordinatorComm);
                var publisher = start(cluster, "publisher", client(coordinatorPort), publisherComm);
                var caller = start(cluster, "caller", client(coordinatorPort), freePort())) {
            String firstId = first.app.id(), publisherId = publisher.app.id(), callerId = caller.app.id();
            publisher.app.eventBus().consumer(serving, message -> message.replySuccess("response"));
            publisher.app.eventBus().consumer(withdrawn, ignored -> {});
            var registration = publisher.app.eventBus().consumer(closed, ignored -> {});
            await(() -> registered(first.app, publisherId, serving) && registered(first.app, publisherId, withdrawn)
                    && registered(first.app, publisherId, closed), "Coordinator did not see the registered consumers");
            publisher.app.eventBus().removeConsumer(withdrawn);
            publisher.app.eventBus().removeConsumerRegistration(registration);
            await(() -> !registered(first.app, publisherId, withdrawn) && !registered(first.app, publisherId, closed),
                    "Consumer removal did not reach the coordinator");
            assertRemoteReply(caller.app, serving);
            var survivingSocket = caller.app.cluster().getNodeById(publisherId).getComSocket();

            first.close();
            assertCanBind(coordinatorPort);
            await(() -> publisher.app.cluster().getNodeById(firstId) == null
                    && caller.app.cluster().getNodeById(firstId) == null, "Old coordinator stayed in membership");
            assertRemoteReply(caller.app, serving);
            Thread.sleep(400); // Keep the endpoint down for several configured retry intervals.

            try (var replacement = start(cluster, "replacement-coordinator", coordinator(coordinatorPort), coordinatorComm)) {
                String replacementId = replacement.app.id();
                await(() -> connectedTo(publisher.app, replacementId) && connectedTo(caller.app, replacementId)
                        && connectedTo(replacement.app, publisherId) && connectedTo(replacement.app, callerId)
                        && registered(replacement.app, publisherId, serving), "Running nodes did not rejoin and restore the registry");
                assertSame(survivingSocket, caller.app.cluster().getNodeById(publisherId).getComSocket());
                assertNull(caller.app.cluster().getNodeById(firstId));
                assertFalse(registered(replacement.app, publisherId, withdrawn));
                assertFalse(registered(replacement.app, publisherId, closed));
                assertRemoteReply(caller.app, serving);

                var callbackCount = new AtomicInteger();
                caller.app.cluster().getCommunicationSpi().onClientClosed(socket -> {
                    if (socket == survivingSocket) callbackCount.incrementAndGet();
                });
                publisher.close();
                await(() -> replacement.app.cluster().getNodeById(publisherId) == null
                        && caller.app.cluster().getNodeById(publisherId) == null
                        && !registered(replacement.app, publisherId, serving), "Departed HTTP peer or its consumer survived shutdown");
                assertEquals(1, callbackCount.get(), "HTTP V2 outgoing socket close must notify the registered observer exactly once");
                assertCanBind(publisherComm);
            }
        }
        assertCanBind(coordinatorPort);
        assertCanBind(coordinatorComm);
    }

    private static boolean registered(EventBusApplication coordinator, String nodeId, String topic) {
        return coordinator.cluster().getDiscoverySpi().getEventBusRegistryService().subscriptions().stream()
                .anyMatch(record -> nodeId.equals(record.nodeId()) && topic.equals(record.topic()));
    }

    private static boolean connectedTo(EventBusApplication app, String nodeId) {
        var peer = app.cluster().getNodeById(nodeId);
        var connection = peer == null ? null : peer.getComSocket();
        return connection != null && connection.isActive();
    }

    private static void assertRemoteReply(EventBusApplication caller, String topic) throws Exception {
        var reply = new CompletableFuture<EventBusMessage>();
        caller.eventBus().request(topic, "request", reply::complete);
        var message = reply.get(5, SECONDS);
        assertTrue(message.succeeded(), () -> String.valueOf(message.cause()));
        assertEquals("response", message.getPayload().toString());
    }

    private static DiscoveryConfig tcp(int listen, List<String> seeds) {
        var config = new DiscoveryConfig(address(listen)).setIps(seeds);
        config.getServerConfig().setWorkerThreads(1);
        return config;
    }

    private static DiscoveryConfig coordinator(int port) {
        var listener = new HttpDiscoveryServerConfig().setHost(HOST).setPort(port);
        listener.setWorkerThreads(1);
        return new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP).setHttpDiscoveryServerConfig(listener);
    }

    private static DiscoveryConfig client(int port) {
        return new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP)
                .setDiscoveryServerAddress("http://" + HOST + ":" + port + "/dsc").setReconnectInterval(100);
    }

    private RunningNode start(String cluster, String name, DiscoveryConfig discovery, int communicationPort) throws Exception {
        var runtime = AppRookConfig.defaultConfig();
        runtime.setCachePersistenceDirectory(storage.resolve(name).toString());
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var communication = new CommunicationSpiConfig(address(communicationPort));
        communication.getServerConfig().setWorkerThreads(1);
        var clusterConfig = new ClusterConfig(cluster).setCommunicationSpiConfig(communication).setDiscoverySpiConfig(discovery);
        clusterConfig.setConnectionLostDelay(150);
        var app = new EventBusApplication(name, runtime);
        app.setClusterConfig(clusterConfig);
        app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
        var node = new RunningNode(app);
        try {
            WilabsClusterTestLauncher.<EventBusApplication>await(app::deploy);
            return node;
        } catch (Exception failure) {
            try { node.close(); }
            catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private static final class RunningNode implements AutoCloseable {
        private final EventBusApplication app;
        private boolean closed;

        RunningNode(EventBusApplication app) { this.app = app; }

        @Override public void close() throws Exception {
            if (closed) return;
            closed = true;
            try {
                if (app.cluster() != null) WilabsClusterTestLauncher.<Void>await(app.cluster()::stop);
            } finally {
                var context = app.getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
                var worker = app.getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS);
                context.get(5, SECONDS);
                worker.get(5, SECONDS);
            }
        }
    }

    private static void await(BooleanSupplier condition, String message) throws InterruptedException {
        long deadline = System.nanoTime() + SECONDS.toNanos(10);
        do {
            if (condition.getAsBoolean()) return;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        fail(message);
    }

    private static SocketAddress address(int port) { return SocketAddress.inetSocketAddress(port, HOST); }

    private static int freePort() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            return socket.getLocalPort();
        }
    }

    private static void assertCanBind(int port) throws Exception {
        try (var socket = new ServerSocket(port, 1, InetAddress.getByName(HOST))) {
            assertTrue(socket.isBound());
        }
    }
}
