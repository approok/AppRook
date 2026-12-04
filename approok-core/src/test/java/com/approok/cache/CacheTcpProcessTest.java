package com.approok.cache;

import com.approok.core.json.JsonObject;
import com.approok.core.type.CacheMode;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Process-isolated integration tests: all cache delivery uses real loopback TCP sockets.
 * Run: mvn -f approok-core/pom.xml -Dtest=CacheTcpProcessTest test
 * Each test owns its JVMs, ephemeral ports and temporary journal directories; no user node is touched.
 */
@Timeout(90)
class CacheTcpProcessTest {
    private static final int DEFAULT_RESPONSE_TIMEOUT_MS = 600;
    private static final int CRUD_REPLICA_RESPONSE_TIMEOUT_MS = 3_000;
    private static final int CRUD_CLIENT_RESPONSE_TIMEOUT_MS = 8_000;

    @TempDir Path root;
    private final List<Node> processes = new ArrayList<>();

    private final class Node {
        final String id;
        final Path directory, log;
        final Process process;
        final BufferedWriter input;
        final BlockingQueue<JsonObject> responses = new LinkedBlockingQueue<>();
        final JsonObject info;
        Node(String id, CacheMode mode) throws Exception {
            this(id, mode, DEFAULT_RESPONSE_TIMEOUT_MS);
        }
        Node(String id, CacheMode mode, int responseTimeoutMillis) throws Exception {
            this.id = id; directory = Files.createDirectories(root.resolve(id));
            log = root.resolve(id + "-" + processes.size() + ".log");
            int port;
            try (var available = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) { port = available.getLocalPort(); }
            String java = Path.of(System.getProperty("java.home"), "bin",
                    System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
            process = new ProcessBuilder(java, "-Dio.netty.eventLoopThreads=2", "-cp",
                    System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                    TcpCacheNodeProcess.class.getName(), id, Integer.toString(port), directory.toString(),
                    mode.name(), Integer.toString(responseTimeoutMillis))
                    .redirectErrorStream(true).start();
            processes.add(this);
            input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.UTF_8));
            Thread.ofPlatform().daemon().name("cache-child-output-" + id).start(() -> {
                try (var reader = process.inputReader(StandardCharsets.UTF_8); var output = Files.newBufferedWriter(log)) {
                    for (String line; (line = reader.readLine()) != null;) {
                        output.write(line); output.newLine(); output.flush();
                        if (line.startsWith(TcpCacheNodeProcess.PREFIX)) responses.add(new JsonObject(line.substring(TcpCacheNodeProcess.PREFIX.length())));
                    }
                } catch (Exception error) { responses.add(new JsonObject().put("ok", false).put("error", error.toString())); }
            });
            info = response(); assertTrue(info.getBoolean("ready", false), this::diagnostics);
            assertEquals(process.pid(), info.getLong("pid"));
        }
        String diagnostics() {
            try { String text = Files.readString(log); return id + " pid=" + process.pid() + "\n" + text.substring(Math.max(0, text.length() - 16000)); }
            catch (Exception error) { return id + ": " + error; }
        }
        JsonObject response() throws Exception {
            JsonObject result = responses.poll(12, TimeUnit.SECONDS);
            assertNotNull(result, this::diagnostics); return result;
        }
        JsonObject send(JsonObject request) throws Exception {
            assertTrue(process.isAlive(), this::diagnostics);
            input.write(request.encode()); input.newLine(); input.flush();
            JsonObject result = response(); assertTrue(result.getBoolean("ok", false), () -> result + "\n" + diagnostics()); return result;
        }
        JsonObject command(String name) throws Exception { return send(new JsonObject().put("command", name)); }
        JsonObject state() throws Exception { return command("state"); }
        String put(String key, String value) throws Exception {
            return send(new JsonObject().put("command", "put").put("key", key).put("value", value)).getString("operation");
        }
        String remove(String key) throws Exception {
            return send(new JsonObject().put("command", "remove").put("key", key)).getString("operation");
        }
        JsonObject result(String operation) throws Exception {
            return send(new JsonObject().put("command", "result").put("operation", operation));
        }
        JsonObject completed(String operation) throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            JsonObject result;
            do {
                result = result(operation);
                if (result.getBoolean("done") && result.getInteger("completions") == 1) {
                    return result;
                }
                Thread.sleep(30);
            } while (System.nanoTime() < deadline);
            fail("Operation did not complete: " + result + "\n" + diagnostics()); return null;
        }
        JsonObject done(String operation) throws Exception {
            JsonObject result = completed(operation);
            assertFalse(result.getBoolean("failed"), () -> id + " operation " + operation + ": " + result + "\n" + nodeDiagnostics());
            return result;
        }
        void connect(Node other) throws Exception { send(new JsonObject().put("command", "connect").put("peer", other.id)); }
        void fault(String action, int code) throws Exception { send(new JsonObject().put("command", "fault").put("action", action).put("code", code)); }
        void kill() throws Exception { process.destroyForcibly(); assertTrue(process.waitFor(8, TimeUnit.SECONDS)); }
        void crashed() throws Exception { assertTrue(process.waitFor(10, TimeUnit.SECONDS), this::diagnostics); assertEquals(79, process.exitValue(), this::diagnostics); }
        List<JsonObject> audit() throws Exception {
            Path file = directory.resolve("audit.jsonl");
            if (!Files.exists(file)) return List.of();
            return Files.readAllLines(file).stream().filter(line -> !line.isBlank()).map(JsonObject::new).toList();
        }
    }

    @AfterEach void stopChildren() throws Exception {
        for (Node node : processes) if (node.process.isAlive()) node.process.destroyForcibly();
        for (Node node : processes) assertTrue(node.process.waitFor(8, TimeUnit.SECONDS), node::diagnostics);
    }
    private Node start(String id) throws Exception { return new Node(id, CacheMode.PARTITIONED); }
    private void members(Node... nodes) throws Exception {
        for (var node : nodes) for (var peer : nodes) if (peer != node)
            node.send(new JsonObject().put("command", "peer").put("peer", peer.info));
    }
    @FunctionalInterface private interface Check { boolean evaluate() throws Exception; }
    private void eventually(Check check) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!check.evaluate()) {
            if (System.nanoTime() > deadline) fail("Condition timed out\n" + nodeDiagnostics());
            Thread.sleep(30);
        }
    }
    private String nodeDiagnostics() { return String.join("\n", processes.stream().map(Node::diagnostics).toList()); }

    private void drained(Node node) throws Exception { eventually(() -> node.state().getJsonArray("pending").size() == 0); }
    private void offline(Node node, Node peer) throws Exception {
        eventually(() -> !node.state().getJsonObject("connections").getBoolean(peer.id));
    }
    private static List<JsonObject> receives(List<JsonObject> events) {
        return events.stream().filter(e -> "receive".equals(e.getString("kind"))).toList();
    }
    private void assertAppliedInOrder(Node node, int count) throws Exception {
        List<Long> actual = receives(node.audit()).stream().filter(e -> e.getBoolean("applied")).map(e -> e.getLong("sequence")).toList();
        assertEquals(java.util.stream.LongStream.rangeClosed(1, count).boxed().toList(), actual);
    }

    @Test void clientsResolveOnlyTheCommittedAuthorityPlacementAcrossDisconnectAndRestart() throws Exception {
        Node primary = start("primary"), replica = start("replica"), client = start("client");
        members(primary, replica, client);
        client.connect(primary);
        String authority = primary.info.getString("identity");
        var publish = new JsonObject().put("command", "publishPlacement").put("authority", authority);
        var resolve = new JsonObject().put("command", "resolvePlacement").put("authority", authority);

        assertTrue(replica.completed(replica.send(publish).getString("operation")).getBoolean("failed"));
        assertTrue(client.completed(client.send(resolve).getString("operation")).getBoolean("failed"));
        var original = primary.done(primary.send(publish).getString("operation")).getJsonObject("value");
        assertEquals(1L, original.getLong("version"));
        assertEquals(16, original.getJsonArray("partitions").size());
        assertEquals(original.toMap(), client.done(client.send(resolve).getString("operation")).getJsonObject("value").toMap());

        primary.kill();
        offline(client, primary);
        assertTrue(client.completed(client.send(resolve).getString("operation")).getBoolean("failed"));
        Node recovered = start("primary");
        assertEquals(authority, recovered.info.getString("identity"));
        assertEquals(original.toMap(), recovered.done(recovered.send(publish).getString("operation")).getJsonObject("value").toMap());
        members(recovered, client);
        client.connect(recovered);
        assertEquals(original.toMap(), client.done(client.send(resolve).getString("operation")).getJsonObject("value").toMap());
    }

    @Test void disconnectedAndRestartedStoreCannotReopenItsFrozenPartitionTerm() throws Exception {
        Node authority = start("primary"), replica = start("replica");
        members(authority, replica);
        replica.connect(authority);
        String identity = authority.info.getString("identity");
        var publish = new JsonObject().put("command", "publishPlacement").put("authority", identity);
        var open = new JsonObject().put("command", "openShard").put("authority", identity).put("partition", 0);
        var first = authority.done(authority.send(publish).getString("operation"))
                .getJsonObject("value").getJsonArray("partitions").getList(List.class).getFirst().getFirst();
        Node source = first.equals(identity) ? authority : replica;
        Node target = source == authority ? replica : authority;
        source.done(source.send(open).getString("operation"));
        target.done(target.send(open).getString("operation"));

        var freeze = new JsonObject().put("command", "freezeShard").put("partition", 0).put("term", 1L)
                .put("peerIdentity", target.info.getString("identity"));
        assertEquals(0L, source.send(freeze).getLong("sequence"));

        source.kill();
        offline(target, source);
        var write = new JsonObject().put("command", "writeShard").put("partition", 0).put("term", 2L)
                .put("peer", source.id).put("peerIdentity", source.info.getString("identity"));
        assertTrue(target.completed(target.send(write).getString("operation")).getBoolean("failed"));

        Node recovered = start(source.id);
        members(recovered, target);
        recovered.connect(target);
        recovered.done(recovered.send(open).getString("operation"));
        write.put("term", 1L).put("peer", target.id).put("peerIdentity", target.info.getString("identity"));
        assertTrue(recovered.completed(recovered.send(write).getString("operation")).getBoolean("failed"));
        assertEquals(0L, recovered.send(freeze).getLong("sequence"));
    }

    @Test void partitionTransferResumesBeforeAndAfterThePlacementCommit() throws Exception {
        Node authority = start("client"), storeA = start("primary"), storeB = start("replica");
        connectAuthority(authority, storeA, storeB);
        String authorityId = authority.info.getString("identity");
        var publish = new JsonObject().put("command", "publishPlacement").put("authority", authorityId);
        var resolve = new JsonObject().put("command", "resolvePlacement").put("authority", authorityId);
        var open = shardCommand("openShard", authorityId, 1L, null);
        var original = operation(authority, publish).getJsonObject("value");
        Object first = original.getJsonArray("partitions").getList(List.class).getFirst().getFirst();
        Node source = first.equals(storeA.info.getString("identity")) ? storeA : storeB;
        Node target = source == storeA ? storeB : storeA;
        String sourceIdentity = source.info.getString("identity"), targetIdentity = target.info.getString("identity");
        var provision = shardCommand("provisionShard", authorityId, 1L, null);
        operation(source, provision);
        operation(target, provision);
        assertTrue(authority.completed(authority.send(provision).getString("operation")).getBoolean("failed"));
        operation(source, open);
        operation(target, open);
        var transfer = shardCommand("transferShard", authorityId, 1L, targetIdentity);
        assertTrue(target.completed(target.send(transfer).getString("operation")).getBoolean("failed"));

        var sourceWrite = shardCommand("writeShard", authorityId, 1L, targetIdentity).put("peer", target.id);
        var targetWrite = shardCommand("writeShard", authorityId, 2L, sourceIdentity).put("peer", source.id);
        assertEquals(1L, operation(source, sourceWrite).getLong("value"));
        assertEquals("value", target.send(shardCommand("applyShard", authorityId, 1L, sourceIdentity)
                .put("sequence", 1L)).getString("value"));
        source.send(shardCommand("ackShard", authorityId, 1L, targetIdentity));

        authority.send(new JsonObject().put("command", "disconnect").put("peer", target.id));
        offline(authority, target);
        assertTrue(authority.completed(authority.send(transfer).getString("operation")).getBoolean("failed"));
        assertEquals(1L, operation(authority, resolve).getJsonObject("value").getLong("version"));
        assertTrue(source.completed(source.send(sourceWrite).getString("operation")).getBoolean("failed"));
        assertTrue(target.completed(target.send(targetWrite).getString("operation")).getBoolean("failed"));

        authority.kill();
        Node resumed = start("client");
        connectAuthority(resumed, source, target);
        target.fault("rejectInstall", TcpMessageCode.TCP_COM_PARTITION_TRANSFER);
        var lostInstall = resumed.completed(resumed.send(transfer).getString("operation"));
        assertTrue(lostInstall.getBoolean("failed"), lostInstall::toString);
        assertTrue(lostInstall.getString("cause").contains("Injected partition install rejection"), lostInstall::toString);
        var committed = operation(resumed, resolve).getJsonObject("value");
        assertEquals(2L, committed.getLong("version"));
        assertEquals(2, ((Number) committed.getJsonArray("primaryTerms").getValue(0)).intValue());
        assertEquals(targetIdentity, committed.getJsonArray("partitions").getList(List.class).getFirst().getFirst());
        assertTrue(source.completed(source.send(sourceWrite).getString("operation")).getBoolean("failed"));
        assertTrue(target.completed(target.send(targetWrite).getString("operation")).getBoolean("failed"));

        resumed.kill();
        Node recovered = start("client");
        connectAuthority(recovered, source, target);
        assertEquals(committed.toMap(), operation(recovered, transfer).getJsonObject("value").toMap());
        assertEquals(committed.toMap(), operation(recovered, transfer).getJsonObject("value").toMap());
        assertEquals(committed.toMap(), operation(source, resolve).getJsonObject("value").toMap());
        assertEquals(2L, operation(target, targetWrite).getLong("value"));
        sourceWrite.put("term", 2L);
        assertTrue(source.completed(source.send(sourceWrite).getString("operation")).getBoolean("failed"));
    }

    @Test void keyedPartitionDataSurvivesReplicaOutagePrimaryRestartAndTransfer() throws Exception {
        Node authority = start("client"), storeA = start("primary"), storeB = start("replica"), storeC = start("store-c");
        connectAuthority(authority, storeA, storeB, storeC);
        String authorityId = authority.info.getString("identity");
        String key = "sku-42";
        int partition = PartitionLayout.partitionOf(key, PartitionKeyStrategy.builtIn(), 16);
        var publish = new JsonObject().put("command", "publishPlacement").put("authority", authorityId);
        var placement = operation(authority, publish).getJsonObject("value");
        List<?> owners = placement.getJsonArray("partitions").getList(List.class).get(partition);
        List<Node> stores = List.of(storeA, storeB, storeC);
        Node primary = storeWithIdentity(stores, owners.getFirst());
        Node replica = storeWithIdentity(stores, owners.getLast());
        Node other = stores.stream().filter(store -> store != primary && store != replica).findFirst().orElseThrow();
        members(primary, replica);
        primary.connect(replica);

        var provision = new JsonObject().put("command", "provisionShard").put("authority", authorityId).put("partition", partition);
        operation(primary, provision);
        operation(replica, provision);
        assertTrue(other.completed(other.send(provision).getString("operation")).getBoolean("failed"));
        try (var files = Files.walk(other.directory)) {
            assertTrue(files.noneMatch(path -> path.toString().endsWith(".partition.wal")));
        }
        operation(authority, new JsonObject().put("command", "openPartitionedData").put("authority", authorityId));
        var get = new JsonObject().put("command", "getPartitionedData").put("key", key);
        var put = new JsonObject().put("command", "putPartitionedData").put("key", key).put("value", "v1");
        assertNull(operation(authority, get).getValue("value"));
        assertEquals("v1", operation(authority, put).getString("value"));
        assertEquals("v1", operation(authority, get).getString("value"));

        primary.send(new JsonObject().put("command", "disconnect").put("peer", replica.id));
        offline(primary, replica);
        offline(replica, primary);
        put.put("value", "v2");
        JsonObject pending = authority.completed(authority.send(put).getString("operation"));
        assertTrue(pending.getBoolean("failed"), pending::toString);
        assertTrue(pending.getString("cause").contains("replica delivery is still pending"), pending::toString);
        primary.kill();

        Node recovered = start(primary.id);
        members(recovered, authority);
        recovered.connect(authority);
        assertEquals("v2", operation(authority, get).getString("value"));
        var transfer = shardCommand("transferShard", authorityId, 1L, replica.info.getString("identity"))
                .put("partition", partition);
        var waitingForReplay = authority.completed(authority.send(transfer).getString("operation"));
        assertTrue(waitingForReplay.getBoolean("failed"), waitingForReplay::toString);
        assertTrue(waitingForReplay.getString("cause").contains("Partition replication is still pending"), waitingForReplay::toString);
        assertTrue(authority.completed(authority.send(get).getString("operation")).getBoolean("failed"));
        assertTrue(authority.completed(authority.send(put).getString("operation")).getBoolean("failed"));

        members(recovered, replica);
        recovered.connect(replica);
        var replay = new JsonObject().put("command", "retryPartitionedData").put("partition", partition);
        operation(authority, replay);
        operation(authority, replay);
        assertEquals(2L, operation(authority, transfer).getJsonObject("value").getLong("version"));
        assertEquals("v2", operation(authority, get).getString("value"));
        assertEquals("v3", operation(authority, put.put("value", "v3")).getString("value"));
        assertEquals("v3", operation(authority, get).getString("value"));
    }

    private static Node storeWithIdentity(List<Node> stores, Object identity) {
        return stores.stream().filter(store -> store.info.getString("identity").equals(identity)).findFirst().orElseThrow();
    }

    private void connectAuthority(Node authority, Node... stores) throws Exception {
        for (Node store : stores) {
            members(authority, store);
            store.connect(authority);
        }
    }

    private static JsonObject shardCommand(String command, String authority, long term, String peerIdentity) {
        return new JsonObject().put("command", command).put("authority", authority).put("partition", 0)
                .put("term", term).put("peerIdentity", peerIdentity);
    }

    private static JsonObject operation(Node node, JsonObject command) throws Exception {
        return node.done(node.send(command).getString("operation"));
    }

    @Test void getGetAllPutAndRemoveWorkAcrossThreeJvmProcesses() throws Exception {
        crudAcrossProcesses(CacheMode.PARTITIONED);
    }

    @Test void replicatedCacheOperationsAlsoUseRealTcpBetweenThreeProcesses() throws Exception {
        crudAcrossProcesses(CacheMode.REPLICATED);
    }

    @Test void startupMetadataSyncNeverReplicatesDataToAClientOutsideTheStoreGroup() throws Exception {
        Node primary = start("primary"), client = start("client"); members(primary, client); client.connect(primary);
        primary.done(primary.put("entries", "lookup-data"));
        client.done(client.command("sync").getString("operation"));
        JsonObject settled = primary.command("contextBarrier");
        assertEquals(0, settled.getJsonArray("pending").size(), "A metadata client must never create an outbox lane");
        assertTrue(receives(client.audit()).isEmpty());
        assertTrue(client.state().getJsonObject("data").toMap().isEmpty());
        assertEquals("lookup-data", client.done(client.command("getAll").getString("operation")).getJsonObject("value").getString("entries"));

        Node replica = start("replica"); members(primary, replica); primary.connect(replica);
        replica.send(new JsonObject().put("command", "seedLocal").put("key", "stale").put("value", "old"));
        replica.done(replica.command("sync").getString("operation")); primary.command("contextBarrier"); drained(primary);
        assertEquals(Map.of("entries", "lookup-data"), replica.state().getJsonObject("data").toMap());
    }

    private void crudAcrossProcesses(CacheMode mode) throws Exception {
        // A forwarded write includes both stores' durable WAL work and the replica's reply.
        Node primary = new Node("primary", mode, CRUD_REPLICA_RESPONSE_TIMEOUT_MS);
        Node replica = new Node("replica", mode, CRUD_REPLICA_RESPONSE_TIMEOUT_MS);
        Node client = new Node("client", mode, CRUD_CLIENT_RESPONSE_TIMEOUT_MS);
        assertEquals(3, Set.of(primary.process.pid(), replica.process.pid(), client.process.pid()).size());
        members(primary, replica, client);
        primary.connect(replica); client.connect(primary); client.connect(replica);
        assertMeshReady(primary, replica, client);
        String payload = "fragmented-message-".repeat(4096);
        assertEquals(payload, client.done(client.put("k", payload)).getString("value")); drained(primary);
        assertEquals(payload, replica.send(new JsonObject().put("command", "get").put("key", "k")).getString("value"));
        assertNull(client.send(new JsonObject().put("command", "get").put("key", "k")).getValue("value"));
        String all = client.command("getAll").getString("operation");
        assertEquals(payload, client.done(all).getJsonObject("value").getString("k"));
        client.done(client.put("k", "updated"));
        assertEquals(List.of("k"), client.done(client.remove("k")).getJsonArray("value").getList()); drained(primary);
        assertTrue(primary.state().getJsonObject("data").toMap().isEmpty()); assertTrue(replica.state().getJsonObject("data").toMap().isEmpty());
        assertEquals(0, client.done(client.command("getAll").getString("operation")).getJsonArray("value").size());
        String localPut = client.send(new JsonObject().put("command", "put").put("cache", "local").put("key", "local").put("value", "only-here")).getString("operation");
        assertNull(client.done(localPut).getValue("value"));
        assertEquals("only-here", client.send(new JsonObject().put("command", "get").put("cache", "local").put("key", "local")).getString("value"));
        String localAll = client.send(new JsonObject().put("command", "getAll").put("cache", "local")).getString("operation");
        assertEquals("only-here", client.done(localAll).getJsonObject("value").getString("local"));
        String localRemove = client.send(new JsonObject().put("command", "remove").put("cache", "local").put("key", "local")).getString("operation");
        assertEquals(List.of("local"), client.done(localRemove).getJsonArray("value").getList());
        assertTrue(primary.state().getJsonObject("data").toMap().isEmpty());
    }

    private void assertMeshReady(Node... nodes) throws Exception {
        for (Node node : nodes) {
            JsonObject connections = node.state().getJsonObject("connections");
            for (Node peer : nodes) {
                if (peer != node)
                    assertTrue(connections.getBoolean(peer.id, false),
                            () -> "TCP link not ready: " + node.id + " -> " + peer.id + "\n" + nodeDiagnostics());
            }
        }
    }

    @Test void disconnectedClientReadsAndMutationsFailOnceOverTheClosedTcpSocket() throws Exception {
        Node primary = start("primary"), client = start("client"); members(primary, client); client.connect(primary);
        client.done(client.put("k", "keep"));
        client.send(new JsonObject().put("command", "disconnect").put("peer", "primary")); offline(client, primary); offline(primary, client);
        List<String> attempts = List.of(client.command("getAll").getString("operation"), client.put("k", "bad"), client.remove("k"));
        for (String operation : attempts) {
            JsonObject result = client.completed(operation);
            assertTrue(result.getBoolean("failed")); assertNotNull(result.getString("cause"));
            assertEquals(1, result.getInteger("completions"));
        }
        assertEquals("keep", primary.state().getJsonObject("data").getString("k"));
        client.connect(primary); assertEquals("keep", client.done(client.command("getAll").getString("operation")).getJsonObject("value").getString("k"));
    }

    @Test void brokenTcpConnectionQueuesMixedOperationsAndReconnectPreservesOrder() throws Exception {
        Node primary = start("primary"), replica = start("replica"); members(primary, replica); primary.connect(replica);
        primary.send(new JsonObject().put("command", "disconnect").put("peer", "replica")); offline(primary, replica); offline(replica, primary);
        for (int i = 0; i < 8; i++) {
            primary.done(primary.put("k", "value-" + i)); primary.done(primary.remove("k"));
        }
        primary.done(primary.put("k", "last")); assertEquals(17, primary.state().getJsonArray("pending").size());
        assertTrue(replica.state().getJsonObject("data").toMap().isEmpty());
        primary.connect(replica); drained(primary);
        assertEquals("last", replica.state().getJsonObject("data").getString("k"));
        assertAppliedInOrder(replica, 17); assertEquals(17, receives(replica.audit()).size());
    }

    @Test void lostAckOnLiveTcpConnectionRetriesWithoutApplyingOrNotifyingTwice() throws Exception {
        Node primary = start("primary"), replica = start("replica"); members(primary, replica); primary.connect(replica);
        replica.fault("dropAck", TcpMessageCode.TCP_COM_CACHE_PUT);
        String put = primary.put("k", "once"); primary.done(put); drained(primary);
        List<JsonObject> events = replica.audit(); List<JsonObject> received = receives(events);
        assertEquals(2, received.size()); assertTrue(received.get(0).getBoolean("applied")); assertFalse(received.get(1).getBoolean("applied"));
        assertEquals(received.get(0).getLong("sequence"), received.get(1).getLong("sequence"));
        assertEquals(1, events.stream().filter(e -> "notify".equals(e.getString("kind"))).count());
        assertTrue(primary.state().getJsonObject("connections").getBoolean("replica"));
        assertEquals(1, primary.result(put).getInteger("completions"));
    }

    @Test void receiverCrashBeforeAckThenSenderCrashRecoversTheOrderedOutboxAndReceipts() throws Exception {
        Node primary = start("primary"), replica = start("replica"); members(primary, replica); primary.connect(replica);
        replica.fault("crash", TcpMessageCode.TCP_COM_CACHE_PUT); primary.put("k", "first"); replica.crashed(); offline(primary, replica);
        primary.done(primary.remove("k")); primary.done(primary.put("k", "last"));
        assertEquals(3, primary.state().getJsonArray("pending").size()); primary.kill();
        Node nextPrimary = start("primary"), nextReplica = start("replica");
        assertEquals(primary.info.getString("identity"), nextPrimary.info.getString("identity"));
        assertEquals(replica.info.getString("identity"), nextReplica.info.getString("identity"));
        assertEquals(3, nextPrimary.state().getJsonArray("pending").size());
        assertEquals("first", nextReplica.state().getJsonObject("data").getString("k"));
        members(nextPrimary, nextReplica); nextPrimary.connect(nextReplica); drained(nextPrimary);
        assertEquals("last", nextReplica.state().getJsonObject("data").getString("k")); assertAppliedInOrder(nextReplica, 3);
        List<JsonObject> received = receives(nextReplica.audit());
        assertEquals(List.of(1L, 1L, 2L, 3L), received.stream().map(e -> e.getLong("sequence")).toList());
        assertEquals(List.of("first", "last"), nextReplica.audit().stream().filter(e -> "notify".equals(e.getString("kind"))).map(e -> e.getString("value")).toList());
        String stream = received.getFirst().getString("stream");
        nextPrimary.kill(); nextReplica.kill();
        Node finalPrimary = start("primary"), finalReplica = start("replica");
        assertEquals(0, finalPrimary.state().getJsonArray("pending").size());
        members(finalPrimary, finalReplica); finalPrimary.connect(finalReplica);
        finalPrimary.done(finalPrimary.put("after", "restart")); drained(finalPrimary);
        assertAppliedInOrder(finalReplica, 4);
        assertEquals(stream, receives(finalReplica.audit()).getLast().getString("stream"));
    }

    @Test void receiverRestartAfterRemoveBeforeAckReplaysReceiptWithoutDeletingNewData() throws Exception {
        Node primary = start("primary"), replica = start("replica"); members(primary, replica); primary.connect(replica);
        primary.done(primary.put("k", "old")); replica.fault("crash", TcpMessageCode.TCP_COM_CACHE_REMOVE);
        String remove = primary.remove("k"); replica.crashed(); offline(primary, replica);
        Node nextReplica = start("replica"); assertTrue(nextReplica.state().getJsonObject("data").toMap().isEmpty());
        nextReplica.send(new JsonObject().put("command", "seedLocal").put("key", "k").put("value", "survivor"));
        members(primary, nextReplica); primary.connect(nextReplica);
        assertEquals(List.of("k"), primary.done(remove).getJsonArray("value").getList()); drained(primary);
        assertEquals("survivor", nextReplica.state().getJsonObject("data").getString("k")); assertAppliedInOrder(nextReplica, 2);
        List<JsonObject> received = receives(nextReplica.audit());
        assertEquals(List.of(1L, 2L, 2L), received.stream().map(e -> e.getLong("sequence")).toList());
        assertFalse(received.getLast().getBoolean("applied"));
    }
}
