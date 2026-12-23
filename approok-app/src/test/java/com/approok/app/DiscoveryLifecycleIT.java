package com.approok.app;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.TcpMessageCode;
import com.approok.testkit.WilabsClusterTestLauncher;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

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

    @Test void abandonedActiveJoinExpiresAndTheQueuedNodeJoins() throws Exception {
        String cluster = "http-join-timeout-" + UUID.randomUUID();
        int coordinatorPort = freePort(), firstComm = freePort();
        var firstOffer = new CompletableFuture<JoinOffer>();
        var secondOffer = new CompletableFuture<JoinOffer>();
        var firstReachedMesh = new CompletableFuture<Void>();
        String topic = "join-timeout.live-traffic";
        String staleTopic = "join-timeout.provisional-consumer";
        var config = coordinator(coordinatorPort);
        ((HttpDiscoveryServerConfig) config.getHttpDiscoveryServerConfig()).setJoinTimeoutMillis(6_000);

        try (var coordinator = configure(cluster, "coordinator", config, freePort(),
                runtime -> withDiscovery("coordinator", runtime, (app, discoveryConfig) ->
                        new HttpDiscoveryV2(app, discoveryConfig) {
                            @Override public synchronized String enqueueJoinRequest(JsonObject entry) {
                                String token = super.enqueueJoinRequest(entry);
                                JoinOffer offer = new JoinOffer(token, getJoinStatus(token).getString("status"));
                                switch (entry.getString("name")) {
                                    case "stopped-during-join" -> firstOffer.complete(offer);
                                    case "queued" -> secondOffer.complete(offer);
                                }
                                return token;
                            }
                        }))) {
            WilabsClusterTestLauncher.<EventBusApplication>await(coordinator.app::deploy);
            try (var publisher = start(cluster, "established", client(coordinatorPort), freePort());
                    var first = configure(cluster, "stopped-during-join", client(coordinatorPort), firstComm,
                            runtime -> withDiscovery("stopped-during-join", runtime, (app, discoveryConfig) ->
                                    new HttpDiscoveryV2(app, discoveryConfig) {
                                        @Override public void createComSocket(SocketAddress address,
                                                Handler<AsyncResult<TCPMessageSocket>> handler) {
                                            // Stop after HTTP admission, before a TCP socket can signal departure.
                                            firstReachedMesh.complete(null);
                                        }
                                    }));
                    var second = configure(cluster, "queued", client(coordinatorPort), freePort(),
                            runtime -> new EventBusApplication("queued", runtime))) {
                publisher.app.eventBus().consumer(topic, message -> message.replySuccess("response"));
                await(() -> registered(coordinator.app, publisher.app.id(), topic), "Established consumer was not registered");
                var discovery = (HttpDiscoveryV2) coordinator.app.cluster().getDiscoverySpi();
                var firstDeploy = new CompletableFuture<AsyncResult<EventBusApplication>>();
                first.app.deploy(firstDeploy::complete);
                JoinOffer active = firstOffer.get(5, SECONDS);
                firstReachedMesh.get(5, SECONDS);
                assertEquals("connecting", active.status());
                var provisional = coordinator.app.cluster().getNodeById(first.app.id());
                assertNotNull(provisional);
                assertNull(provisional.getComSocket());
                // Seed stale registry state while the member is provisional.
                assertNotNull(discovery.getEventBusRegistryService().registerConsumer(staleTopic, first.app.id()));
                assertTrue(registered(coordinator.app, first.app.id(), staleTopic));

                var secondDeploy = new CompletableFuture<AsyncResult<EventBusApplication>>();
                second.app.deploy(secondDeploy::complete);
                JoinOffer waiting = secondOffer.get(5, SECONDS);
                assertEquals("pending", waiting.status());
                assertFalse(secondDeploy.isDone());
                assertNull(coordinator.app.cluster().getNodeById(second.app.id()));
                first.close();
                assertTrue(firstDeploy.get(5, SECONDS).failed());
                assertCanBind(firstComm);
                var joined = secondDeploy.get(12, SECONDS);
                assertTrue(joined.succeeded(), () -> String.valueOf(joined.cause()));
                assertEquals("done", discovery.getJoinStatus(waiting.token()).getString("status"));
                assertNull(discovery.getJoinStatus(active.token()));
                var expiredStatus = new CompletableFuture<AsyncResult<JsonObject>>();
                var secondDiscovery = (HttpDiscoveryV2) second.app.cluster().getDiscoverySpi();
                secondDiscovery.getHttpDiscoveryClient().requestJoinStatus(active.token(), expiredStatus::complete);
                var expired = expiredStatus.get(5, SECONDS);
                assertTrue(expired.failed());
                assertEquals("token not found", expired.cause().getMessage());
                assertNull(coordinator.app.cluster().getNodeById(first.app.id()));
                assertFalse(coordinator.app.cluster().getCommunicationSpi().getCommClients().containsKey(first.app.id()));
                assertFalse(registered(coordinator.app, first.app.id(), staleTopic));
                assertTrue(connectedTo(coordinator.app, second.app.id()));
                assertRemoteReply(second.app, topic);
            }
        }
    }

    @Test void delayedHandshakeCannotReplaceTheSocketOfARetriedJoin() throws Exception {
        String cluster = "http-join-retry-" + UUID.randomUUID();
        int coordinatorPort = freePort();
        var config = coordinator(coordinatorPort);
        ((HttpDiscoveryServerConfig) config.getHttpDiscoveryServerConfig()).setJoinTimeoutMillis(6_000);
        var initialOffer = new CompletableFuture<JsonObject>();
        var delayedHandshake = new CompletableFuture<SocketAddress>();

        try (var coordinator = configure(cluster, "coordinator", config, freePort(),
                    runtime -> withDiscovery("coordinator", runtime, (app, discoveryConfig) ->
                            new HttpDiscoveryV2(app, discoveryConfig) {
                                @Override public synchronized String enqueueJoinRequest(JsonObject entry) {
                                    String token = super.enqueueJoinRequest(entry);
                                    initialOffer.complete(new JsonObject().put("token", token).put("entry", entry));
                                    return token;
                                }
                            }));
                var joining = configure(cluster, "retrying-node", client(coordinatorPort), freePort(),
                    runtime -> withDiscovery("retrying-node", runtime, (app, discoveryConfig) ->
                            new HttpDiscoveryV2(app, discoveryConfig) {
                                @Override public void createComSocket(SocketAddress address,
                                        Handler<AsyncResult<TCPMessageSocket>> handler) {
                                    if (!delayedHandshake.complete(address)) super.createComSocket(address, handler);
                                }
                            }))) {
            WilabsClusterTestLauncher.<EventBusApplication>await(coordinator.app::deploy);
            joining.app.deploy(ignored -> {});
            JsonObject initial = initialOffer.get(5, SECONDS);
            SocketAddress coordinatorAddress = delayedHandshake.get(5, SECONDS);
            var server = (HttpDiscoveryV2) coordinator.app.cluster().getDiscoverySpi();
            var client = (HttpDiscoveryV2) joining.app.cluster().getDiscoverySpi();
            String expiredToken = initial.getString("token");
            var pendingSocket = WilabsClusterTestLauncher.<TCPMessageSocket>await(
                    handler -> client.createComSocket(coordinatorAddress, handler));
            try {
                assertTrue(pendingSocket.isActive());
                assertNull(coordinator.app.cluster().getNodeById(joining.app.id()).getComSocket());
                pendingSocket.closeFuture().get(10, SECONDS);
                assertNull(server.getJoinStatus(expiredToken));
                assertNull(coordinator.app.cluster().getNodeById(joining.app.id()));
            } finally {
                pendingSocket.close();
            }

            var retried = WilabsClusterTestLauncher.<JsonObject>await(handler -> client.getHttpDiscoveryClient()
                    .requestJoin(new JsonArray().add(initial.getJsonObject("entry")), handler));
            String retryToken = retried.getString("token");
            assertNotEquals(expiredToken, retryToken);
            JsonObject coordinatorEntry = retried.getJsonArray("members").getJsonObject(0);

            var retrySocket = WilabsClusterTestLauncher.<TCPMessageSocket>await(
                    handler -> client.createComSocket(coordinatorAddress, handler));
            try {
                var accepted = reportMesh(joining.app, coordinatorEntry, retrySocket, retryToken, false);
                assertTrue(accepted.succeeded(), () -> String.valueOf(accepted.cause()));
                var retryMember = coordinator.app.cluster().getNodeById(joining.app.id());
                var registeredSocket = retryMember.getComSocket();
                assertNotNull(registeredSocket);

                var lateSocket = WilabsClusterTestLauncher.<TCPMessageSocket>await(
                        handler -> client.createComSocket(coordinatorAddress, handler));
                try {
                    assertSame(registeredSocket, retryMember.getComSocket());
                    var expired = reportMesh(joining.app, coordinatorEntry, lateSocket, expiredToken, false);
                    assertTrue(expired.failed());
                    assertEquals("Discovery join is no longer active", expired.cause().getMessage());
                } finally {
                    lateSocket.close().get(5, SECONDS);
                }

                assertSame(registeredSocket, retryMember.getComSocket());
                assertSame(registeredSocket, coordinator.app.cluster().getCommunicationSpi().getCommClients()
                        .get(joining.app.id()));
                assertEquals("connecting", server.getJoinStatus(retryToken).getString("status"));
                var completed = reportMesh(joining.app, coordinatorEntry, retrySocket, retryToken, true);
                assertTrue(completed.succeeded(), () -> String.valueOf(completed.cause()));
                assertEquals("done", server.getJoinStatus(retryToken).getString("status"));
                assertTrue(registeredSocket.isActive());
            } finally {
                retrySocket.close();
            }
        }
    }

    private static AbstractInteractMessage reportMesh(EventBusApplication app, JsonObject entry, TCPMessageSocket socket,
            String token, boolean done) throws Exception {
        var coordinator = ClusterNode.fromJson(entry);
        coordinator.setComSocket(socket);
        var reply = new CompletableFuture<AbstractInteractMessage>();
        var payload = Buffer.buffer(new JsonObject().put("token", token).put("done", done));
        try {
            var message = new TCPMessage().setCode(TcpMessageCode.TCP_DISCOVERY_MESH_STATUS).setPayload(payload);
            app.cluster().getCommunicationSpi().send(coordinator, message, reply::complete);
        } finally {
            payload.release();
        }
        return reply.get(5, SECONDS);
    }

    private record JoinOffer(String token, String status) {}

    private static EventBusApplication withDiscovery(String name, AppRookConfig runtime,
            BiFunction<EventBusApplication, DiscoveryConfig, HttpDiscoveryV2> factory) {
        return new EventBusApplication(name, runtime) {
            @Override public void initAttributes(Map<String, Object> attributes) {
                super.initAttributes(attributes);
                cluster().setDiscoverySpi(factory.apply(this, cluster().getDiscoverySpi().getConfig()));
            }
        };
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
        var node = configure(cluster, name, discovery, communicationPort, runtime -> new EventBusApplication(name, runtime));
        try {
            WilabsClusterTestLauncher.<EventBusApplication>await(node.app::deploy);
            return node;
        } catch (Exception failure) {
            try { node.close(); }
            catch (Exception cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }

    private RunningNode configure(String cluster, String name, DiscoveryConfig discovery, int communicationPort,
            Function<AppRookConfig, EventBusApplication> factory) {
        var runtime = AppRookConfig.defaultConfig();
        runtime.setSecurityProfile(com.approok.core.app.SecurityProfile.DEVELOPMENT);
        runtime.setCachePersistenceDirectory(storage.resolve(name).toString());
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var communication = new CommunicationSpiConfig(address(communicationPort));
        communication.getServerConfig().setWorkerThreads(1);
        var clusterConfig = new ClusterConfig(cluster).setCommunicationSpiConfig(communication).setDiscoverySpiConfig(discovery);
        clusterConfig.setConnectionLostDelay(150);
        var app = factory.apply(runtime);
        app.setClusterConfig(clusterConfig);
        app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
        return new RunningNode(app);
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
