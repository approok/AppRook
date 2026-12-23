package com.approok.bench;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.tls.JksConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.TopologyChangeEventType;

import io.netty.handler.ssl.ClientAuth;

class B1PairRunTest {
    private static B1Pair example() throws Exception {
        return B1Pair.read(Path.of("b1-pair.example.properties"));
    }

    @Test
    void missingInputsAndUnexpectedRolesFailBeforeDeployment(@TempDir Path empty) throws Exception {
        var pair = example();
        assertThrows(IllegalArgumentException.class, () -> new B1PairRun(pair, "discovery"));
        assertThrows(IllegalArgumentException.class, () -> B1PairTls.load(pair, pair.worker, null));
        assertThrows(IllegalArgumentException.class, () -> B1PairTls.load(pair, pair.worker, " "));
        var error = assertThrows(IllegalArgumentException.class,
                () -> B1PairTls.load(pair, pair.driver, empty.toString()));
        assertFalse(error.getMessage().contains(empty.toString()));
    }

    @Test
    void eachRoleHasExactlyOneSeedAndRequiresPeerAuthenticationOnBothChannels() throws Exception {
        var pair = example();
        for (var local : List.of(pair.driver, pair.worker)) {
            var peer = local == pair.driver ? pair.worker : pair.driver;
            var cluster = B1PairTls.configure(pair, local, new JksConfig(), new JksConfig());
            var discovery = cluster.getDiscoverySpiConfig();
            var node = cluster.getCommunicationSpiConfig();
            assertEquals(pair.clusterId, cluster.getClusterId());
            assertEquals(DiscoveryType.TCP, discovery.getDiscoveryType());
            assertEquals(local.nodePort(), node.getServerConfig().getPort());
            assertEquals(local.discoveryPort(), discovery.getServerConfig().getPort());
            assertEquals(List.of(peer.discoveryAddress()), discovery.getIps());
            var seeds = discovery.getRemoteAddress();
            assertEquals(1, seeds.size());
            assertEquals(B1Pair.HOST, seeds.getFirst().host());
            assertEquals(peer.discoveryPort(), seeds.getFirst().port());
            for (var transport : List.of(discovery, node)) {
                assertTrue(transport.isRequirePeerAuthentication());
                var client = transport.getClientConfig();
                var server = transport.getServerConfig();
                assertEquals(B1Pair.HOST, server.getHost());
                assertTrue(server.isSsl());
                assertTrue(client.isSsl());
                assertFalse(client.isTrustAll());
                assertEquals(ClientAuth.REQUIRE, server.getClientAuth());
                assertTrue(client.isHostnameVerification());
                assertEquals("HTTPS", client.getHostnameVerificationAlgorithm());
                assertEquals("JKS", client.getKeyStoreConfig().getType());
                assertEquals("JKS", server.getKeyStoreConfig().getType());
                assertEquals("JKS", client.getTrustStoreConfig().getType());
                assertEquals("JKS", server.getTrustStoreConfig().getType());
            }
        }
    }

    @Test
    void requiresLoopbackIpAndOneUnambiguousMemberUri() throws Exception {
        var pair = example();
        List<?> ip = List.of(7, B1Pair.HOST);
        List<?> driver = List.of(6, pair.driver.identityUri());
        List<?> worker = List.of(6, pair.worker.identityUri());
        String expected = pair.worker.identityUri();
        B1PairTls.verifyNames(List.of(ip, worker), expected);
        assertThrows(IllegalStateException.class, () -> B1PairTls.verifyNames(null, expected));
        assertThrows(IllegalStateException.class, () -> B1PairTls.verifyNames(List.of(ip, driver), expected));
        assertThrows(IllegalStateException.class, () -> B1PairTls.verifyNames(List.of(ip, worker, driver), expected));
        assertThrows(IllegalStateException.class, () -> B1PairTls.verifyNames(List.of(ip, worker, worker), expected));
        assertThrows(IllegalStateException.class, () -> B1PairTls.verifyNames(List.of(List.of(2, "localhost"), worker), expected));
    }

    @Test
    void rejectsExtraMembersDuplicateIdsAndIncorrectWorkerAddresses() throws Exception {
        var pair = example();
        var run = new B1PairRun(pair, "driver");
        var local = member(pair.driver);
        var remote = member(pair.worker);
        var both = List.of(local, remote);
        assertSame(remote, run.requirePeer(both, local.id()));
        assertThrows(IllegalStateException.class, () -> run.requirePeer(List.of(local), local.id()));
        assertThrows(IllegalStateException.class, () -> run.requirePeer(List.of(local, remote, remote), local.id()));
        remote.setComAddress(local.getComAddress());
        assertThrows(IllegalStateException.class, () -> run.requirePeer(both, local.id()));
        remote.setComAddress(SocketAddress.inetSocketAddress(pair.worker.nodePort(), B1Pair.HOST));
        remote.setId(local.id());
        assertThrows(IllegalStateException.class, () -> run.requirePeer(both, local.id()));
    }

    @Test
    void publishedDriverWaitsForItsDelayedJoinAndRejectsAnotherJoin() throws Exception {
        var pair = example();
        var worker = member(pair.worker);
        var driver = member(pair.driver);
        var cluster = new Cluster();
        cluster.setNodes(new HashMap<>(Map.of(worker.id(), worker)));
        var run = new B1PairRun(pair, "worker");
        try (var listener = run.observeTopology(cluster)) {
            // TcpMemberChannels publishes the node before TCPDiscovery dispatches NODE_JOINED.
            cluster.getNodes().put(driver.id(), driver);
            assertEquals(2, cluster.getAllNodes().size());
            var events = cluster.getTopologyChangeHandler();
            assertThrows(TimeoutException.class, () -> run.awaitInitialJoin(0, TimeUnit.SECONDS));
            events.topologyChanged(TopologyChangeEventType.NODE_JOINED, driver);
            run.awaitInitialJoin(0, TimeUnit.SECONDS);
            assertSame(driver, run.requirePeer(cluster.getAllNodes(), worker.id()));
            events.topologyChanged(TopologyChangeEventType.NODE_JOINED, driver);
            assertThrows(IllegalStateException.class,
                    () -> run.requirePeer(cluster.getAllNodes(), worker.id()));
        }
    }

    @Test
    void delayedJoinMustDescribeTheActualPublishedDriver() throws Exception {
        var pair = example();
        var worker = member(pair.worker);
        var driver = member(pair.driver);
        var cluster = new Cluster();
        cluster.setNodes(Map.of(worker.id(), worker, driver.id(), driver));
        var run = new B1PairRun(pair, "worker");
        try (var listener = run.observeTopology(cluster)) {
            // ClusterNode.equals compares IDs. A replacement with the same ID is still a different admission.
            cluster.getTopologyChangeHandler().topologyChanged(TopologyChangeEventType.NODE_JOINED, member(pair.driver));
            run.awaitInitialJoin(0, TimeUnit.SECONDS);
            assertThrows(IllegalStateException.class, () -> run.requirePeer(cluster.getAllNodes(), worker.id()));
        }
    }

    @Test
    void driverRejectsEveryTopologyEventEvenWhenTheVisiblePairIsUnchanged() throws Exception {
        var pair = example();
        var worker = member(pair.worker);
        var driver = member(pair.driver);
        var cluster = new Cluster();
        cluster.setNodes(Map.of(worker.id(), worker, driver.id(), driver));
        for (var event : TopologyChangeEventType.values()) {
            var run = new B1PairRun(pair, "driver");
            try (var listener = run.observeTopology(cluster)) {
                assertSame(worker, run.requirePeer(cluster.getAllNodes(), driver.id()));
                cluster.getTopologyChangeHandler().topologyChanged(event, worker);
                assertThrows(IllegalStateException.class, () -> run.requirePeer(cluster.getAllNodes(), driver.id()),
                        event.name());
            }
        }
    }

    @Test
    void snapshotRejectsReplacedChannelsIdentityOrMembership() throws Exception {
        var pair = example();
        var worker = member(pair.worker);
        var driver = member(pair.driver);
        var cluster = new Cluster();
        cluster.setNodes(new HashMap<>(Map.of(worker.id(), worker, driver.id(), driver)));
        var discovery = new TCPMessageSocket();
        var node = new TCPMessageSocket();
        try {
            worker.setDiscoverySocket(discovery);
            worker.setComSocket(node);
            var initial = new B1PairRun.Snapshot(worker, worker.id(), 2, discovery, node, "TLS", "TLS");
            assertTrue(initial.matches(cluster));
            worker.setDiscoverySocket(node);
            assertFalse(initial.matches(cluster));
            worker.setDiscoverySocket(discovery);
            worker.setComSocket(discovery);
            assertFalse(initial.matches(cluster));
            worker.setComSocket(node);
            worker.setId("changed");
            assertFalse(initial.matches(cluster));
            worker.setId(initial.remoteId());
            assertTrue(initial.matches(cluster));
            cluster.getNodes().put("third", new ClusterNode());
            assertFalse(initial.matches(cluster));
        } finally {
            discovery.unsafe().closeForcibly();
            node.unsafe().closeForcibly();
        }
    }

    private static ClusterNode member(B1Pair.Member role) {
        var node = new ClusterNode();
        node.setName(role.name());
        node.setId(role.name() + "-id");
        node.setComAddress(SocketAddress.inetSocketAddress(role.nodePort(), B1Pair.HOST));
        return node;
    }

    @Test
    void rejectsMixedOrMissingRespondersAndIncompleteSamples() {
        var valid = Map.<String, Object>of("route", "lookup", "verifyEcho", true, "requestsSent", 4L,
                "responsesReceived", 4L, "succeeded", 3L, "latency", Map.of("count", 3L),
                "repliesPerNode", Map.of("worker", 3L), "failed", 0L, "responseFailures", 0L, "droppedRequests", 0L);
        var metrics = new HashMap<>(valid);
        metrics.put("echoMismatches", 0L);
        B1PairRun.verifyResults(metrics, "worker");
        Map.of("repliesPerNode", Map.of("worker", 2L, "other", 1L), "responsesReceived", 3L,
                "latency", Map.of("count", 2L), "succeeded", 0L, "verifyEcho", false, "route", "direct",
                "echoMismatches", 1L, "droppedRequests", 1L, "responseFailures", 1L, "failed", 1L)
                .forEach((key, value) -> {
                    var invalid = new HashMap<>(metrics);
                    invalid.put(key, value);
                    assertThrows(IllegalStateException.class, () -> B1PairRun.verifyResults(invalid, "worker"), key);
                });
        assertThrows(IllegalStateException.class, () -> B1PairRun.verifyResults(metrics, "absent"));
    }
}
