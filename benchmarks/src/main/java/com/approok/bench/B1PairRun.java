package com.approok.bench;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.SecurityProfile;
import com.approok.core.async.Future;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.TCPDiscovery;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.TopologyChangeEventType;

/** Authenticated two-process loopback rehearsal. Each role has its own TLS directory. */
final class B1PairRun {
    record Snapshot(ClusterNode remote, String remoteId, int members, TCPMessageSocket discovery,
                    TCPMessageSocket node, String discoveryProtocol, String nodeProtocol) {
        boolean matches(Cluster cluster) {
            var nodes = cluster.getNodes();
            return nodes.size() == members && nodes.get(remoteId) == remote && remoteId.equals(remote.id())
                    && discovery == remote.getDiscoverySocket() && node == remote.getComSocket();
        }
    }

    private final B1Pair pair;
    private final B1Pair.Member local;
    private final B1Pair.Member peer;
    private final CompletableFuture<ClusterNode> initialJoin = new CompletableFuture<>();
    private final CompletableFuture<TopologyChangeEventType> changed = new CompletableFuture<>();
    private final List<String> changes = new CopyOnWriteArrayList<>();

    B1PairRun(B1Pair pair, String role) {
        this.pair = pair;
        local = switch (role) {
            case "driver" -> pair.driver;
            case "worker" -> pair.worker;
            default -> throw new IllegalArgumentException("Expected b1-pair worker or driver");
        };
        peer = local == pair.driver ? pair.worker : pair.driver;
    }

    static void run(String[] argv) throws Exception {
        if (argv.length != 3 && !(argv.length == 4 && "driver".equals(argv[1]))) {
            throw new IllegalArgumentException("Expected b1-pair worker|driver <file> [driver-results-directory]");
        }
        var run = new B1PairRun(B1Pair.read(Path.of(argv[2])), argv[1]);
        run.start(System.getenv("APPROOK_B1_TLS_DIR"), argv.length == 4 ? argv[3] : "results/local");
    }

    private void start(String directory, String results) throws Exception {
        var config = B1PairTls.load(pair, local, directory);
        var args = new Args(pair.driverOptions.toArray(String[]::new), 0);
        try (var node = Node.createPair(args, local.name(), config)) {
            node.deploy();
            if (SecurityProfile.forDeployment(node.app) != SecurityProfile.PRODUCTION
                    || !(node.app.cluster().getDiscoverySpi() instanceof TCPDiscovery)) {
                throw new IllegalStateException("B1 pair requires Production and TCP Discovery");
            }
            try (var listener = observeTopology(node.app.cluster())) {
                System.out.println("B1 PAIR LISTENING " + local.name() + " Production");
                if (local == pair.driver) node.awaitMembers(2, 120_000);
                else awaitInitialJoin(120, TimeUnit.SECONDS);
                var initial = verifyPair(node);
                System.out.println("B1 PAIR VERIFIED " + local.name() + " members=" + initial.members()
                        + " discovery=mTLS node=mTLS " + initial.discoveryProtocol() + "/" + initial.nodeProtocol());
                if (local == pair.worker) serve(node, initial, args);
                else drive(node, initial, args, results);
            }
        }
    }

    AutoCloseable observeTopology(Cluster cluster) {
        return cluster.addTopologyListener((event, member) -> {
            // The driver finishes its outbound join during deploy. The worker announces readiness
            // only after subscribing, and must see the inbound join before it can serve echoes.
            if (local == pair.worker && event == TopologyChangeEventType.NODE_JOINED
                    && initialJoin.complete(member)) {
                return Future.succeededFuture();
            }
            changes.add(event.name());
            changed.complete(event);
            if (local == pair.worker && !initialJoin.isDone()) {
                initialJoin.completeExceptionally(new IllegalStateException("Unexpected B1 topology event: " + event));
            }
            System.out.println("B1 PAIR TOPOLOGY " + event);
            return Future.succeededFuture();
        });
    }

    void awaitInitialJoin(long timeout, TimeUnit unit) throws Exception {
        initialJoin.get(timeout, unit);
    }

    private Snapshot verifyPair(Node node) throws Exception {
        var members = node.app.cluster().getAllNodes();
        ClusterNode remote = requirePeer(members, node.app.id());
        var discovery = remote.getDiscoverySocket();
        var transport = remote.getComSocket();
        String discoveryProtocol = B1PairTls.verifyChannel(discovery, local, peer, true);
        String nodeProtocol = B1PairTls.verifyChannel(transport, local, peer, false);
        if (!remote.id().equals(transport.clusterPeerId()) || !changes.isEmpty()) {
            throw new IllegalStateException("B1 pair membership or transport changed");
        }
        return new Snapshot(remote, remote.id(), members.size(), discovery, transport, discoveryProtocol, nodeProtocol);
    }

    ClusterNode requirePeer(List<ClusterNode> members, String localId) {
        if (members.size() != 2 || members.stream().filter(n -> localId.equals(n.id())
                && local.name().equals(n.getName())).count() != 1) {
            throw new IllegalStateException("Expected exactly two B1 members including this role");
        }
        var remote = members.stream().filter(n -> n.id() != null && !n.id().isBlank() && !localId.equals(n.id()))
                .findFirst().orElseThrow(() -> new IllegalStateException("Missing distinct B1 peer"));
        if (!changes.isEmpty() || (local == pair.worker && initialJoin.getNow(null) != remote)) {
            throw new IllegalStateException("B1 pair membership changed");
        }
        if (!peer.name().equals(remote.getName()) || remote.getComAddress() == null
                || !B1Pair.HOST.equals(remote.getComAddress().host()) || peer.nodePort() != remote.getComAddress().port()) {
            throw new IllegalStateException("Unexpected B1 peer role or advertised Node TCP address");
        }
        return remote;
    }

    private void serve(Node node, Snapshot driver, Args args) throws Exception {
        var bus = node.app.eventBus();
        try (var registration = bus.consumerExclusive(B1EventBus.ECHO, message -> {
            if (changed.isDone() || !driver.matches(node.app.cluster())
                    || !(message.getSocket() instanceof TCPMessageSocket socket)
                    || !driver.remoteId().equals(socket.clusterPeerId())) {
                message.replyFail("B1 pair requires the verified driver");
                return;
            }
            var body = message.getMessageBody();
            try {
                message.replySuccess(body);
            } finally {
                if (body != null) body.release();
            }
        })) {
            System.out.println("B1 PAIR WORKER READY consumers=1");
            long timeout = 120L + args.integer("warmup-s", 0) + args.integer("duration-s", 0);
            if (changed.get(timeout, TimeUnit.SECONDS) != TopologyChangeEventType.NODE_LEFT) {
                throw new IllegalStateException("Unexpected B1 pair topology event");
            }
        }
    }

    private void drive(Node node, Snapshot initial, Args args, String results) throws Exception {
        var worker = initial.remote();
        var bus = node.app.eventBus();
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (Node.await(bus.exploreRemoteConsumer(worker, B1EventBus.ECHO), 5) == null) {
            if (changed.isDone() || System.nanoTime() >= deadline) throw new IllegalStateException("B1 worker unavailable");
            Thread.sleep(100);
        }
        var before = checkResponder(node, initial);
        var metrics = B1EventBus.drive(node, args, worker);
        args.rejectUnknown();
        var after = checkResponder(node, initial);
        verifyResults(metrics, initial.remoteId());

        var result = new LinkedHashMap<String, Object>();
        result.put("benchmark", "b1");
        result.put("driver", node.name);
        result.put("securityProfile", SecurityProfile.forDeployment(node.app).name());
        result.put("clusterMembersAtStart", before.members());
        result.put("clusterMembersAfterDrain", after.members());
        var observedChanges = List.copyOf(changes);
        if (!observedChanges.isEmpty()) throw new IllegalStateException("B1 topology changed: " + observedChanges);
        result.put("topologyChanges", observedChanges);
        result.put("pair", Map.of("clusterId", pair.clusterId, "driverId", node.app.id(), "workerId", initial.remoteId(),
                "driverIdentity", local.identityUri(), "workerIdentity", peer.identityUri(),
                "tcpDiscovery", "mTLS", "nodeTcp", "mTLS", "remoteResponders", 1,
                "discoveryProtocol", before.discoveryProtocol(), "nodeProtocol", before.nodeProtocol()));
        result.put("params", Report.params(args.used()));
        result.put("environment", Report.environment());
        result.put("metrics", metrics);
        System.out.println("RESULT " + Report.write(results, "b1-pair", result).toAbsolutePath());
    }

    private Snapshot checkResponder(Node node, Snapshot initial) throws Exception {
        if (node.app.eventBus().getLocalConsumers().containTopic(B1EventBus.ECHO)
                || !B1EventBus.consumerNodes(node).equals(List.of(initial.remote()))) {
            throw new IllegalStateException("B1 pair requires exactly one verified remote echo worker");
        }
        Snapshot current = verifyPair(node);
        if (!initial.matches(node.app.cluster()) || !initial.equals(current)) {
            throw new IllegalStateException("B1 pair channels changed");
        }
        return current;
    }

    static void verifyResults(Map<String, Object> metrics, String workerId) {
        long sent = ((Number) metrics.get("requestsSent")).longValue();
        long successes = ((Number) metrics.get("succeeded")).longValue();
        var latency = (Map<?, ?>) metrics.get("latency");
        if (sent <= 0 || sent != ((Number) metrics.get("responsesReceived")).longValue()
                || successes <= 0 || successes > sent || successes != ((Number) latency.get("count")).longValue()
                || !Map.of(workerId, successes).equals(metrics.get("repliesPerNode"))
                || !"lookup".equals(metrics.get("route")) || !Boolean.TRUE.equals(metrics.get("verifyEcho"))) {
            throw new IllegalStateException("Invalid B1 pair reply counts, route or worker");
        }
        for (String counter : List.of("failed", "responseFailures", "droppedRequests", "echoMismatches")) {
            if (((Number) metrics.get(counter)).longValue() != 0) {
                throw new IllegalStateException("B1 pair rejected due to " + counter);
            }
        }
    }
}
