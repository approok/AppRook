package com.approok.examples.cache;

import java.io.BufferedWriter;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import com.approok.core.json.JsonObject;

/**
 * Demonstrates election and durable outbox handoff for a replicated cache. Three store
 * JVMs share HTTP discovery. The launcher interrupts one replication connection,
 * crashes the primary and verifies that the elected primary accepts writes only
 * after it recovers the missing operations from the former primary's disk.
 */
public final class PersistentCacheFailoverExample {

    private static final String FIRST = "reserved";
    private static final String LAST = "packed";
    private static final String NEXT = "shipped";

    private PersistentCacheFailoverExample() {
    }

    /**
     * Runs the isolated cluster, verifies the readiness gate and checks the order observed by
     * the replica. The printed run directory retains the cache journals and process logs.
     *
     * @param args unused command-line arguments
     * @throws Exception if the cluster or any verification fails
     */
    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            throw new IllegalArgumentException("Run PersistentCacheFailoverExample without arguments");
        }
        Path run = Files.createTempDirectory("approok-cache-failover-");
        int discoveryPort = loopbackPort();
        System.out.println("Cache failover run directory: " + run);

        try (var discovery = new Node(run, discoveryPort, "discovery", "discovery");
                var former = new Node(run, discoveryPort, "primary", "primary-before-crash");
                var successor = new Node(run, discoveryPort, "backup", "backup");
                var replica = new Node(run, discoveryPort, "replica", "replica")) {
            former.command("create");
            var firstPrimary = awaitState(former, "publish the initial primary term",
                    state -> state.getBoolean("ready", false));
            awaitState(successor, "receive the cache definition", state -> state.getBoolean("exists"));
            awaitState(replica, "receive the cache definition", state -> state.getBoolean("exists"));
            replica.command("watch");
            former.command("interrupt-replication");

            former.command("enqueue", FIRST);
            former.command("enqueue", LAST);
            awaitState(successor, "replicate the last value to the backup", state -> LAST.equals(state.getString("value")));
            awaitState(former, "keep both writes pending for the isolated replica",
                    state -> state.getJsonArray("pendingTargets").getList().equals(List.of(replica.id, replica.id))
                            && state.getInteger("intercepted") > 0);
            require(replica.command("state").getString("value") == null, "The isolated replica received an early write");

            former.crash();
            verifyJournal(run.resolve("primary-data"));
            var elected = awaitState(successor, "elect the backup",
                    state -> successor.id.equals(state.getString("primary")));
            require(elected.getLong("term") > firstPrimary.getLong("term"), "Expected a higher primary term");
            require(!elected.getBoolean("ready"), "Elected primary became writable with an unrecovered outbox");
            var rejection = successor.command("write", "too-early");
            require(("Cache primary is recovering its durable outbox: " + FailoverCacheNode.CACHE)
                    .equals(rejection.getString("rejected")), "Expected the durable outbox readiness error: " + rejection.encode());
            require(LAST.equals(successor.command("state").getString("value"))
                    && replica.command("state").getJsonArray("events").size() == 0, "The rejected write changed cache state");
            System.out.printf("Primary changed from primary (term %d) to backup (term %d); early write rejected%n",
                    firstPrimary.getLong("term"), elected.getLong("term"));

            try (var returned = new Node(run, discoveryPort, "primary", "primary-after-crash")) {
                require(!former.id.equals(returned.id) && former.durableId.equals(returned.durableId),
                        "The restarted process must have a fresh runtime ID and the original durable identity");
                awaitState(successor, "finish outbox recovery", state -> state.getBoolean("ready")
                        && successor.id.equals(state.getString("primary")) && state.getLong("term").equals(elected.getLong("term")));
                var recovered = awaitState(replica, "apply the last recovered value", state -> LAST.equals(state.getString("value")));
                awaitState(returned, "clear the former primary's outbox", state -> state.getInteger("pending", -1) == 0);
                require(recovered.getJsonArray("events").getList().equals(List.of(FIRST, LAST)),
                        "Expected both pending writes in order: " + recovered.encode());
                System.out.println("Former primary returned with the same durable identity; replica applied [reserved, packed]");

                var write = successor.command("write", NEXT);
                require(NEXT.equals(write.getString("written")), "The new primary did not acknowledge the write: " + write.encode());
                var replicated = awaitState(replica, "observe the acknowledged write", state -> NEXT.equals(state.getString("value")));
                require(replicated.getJsonArray("events").getList().equals(List.of(FIRST, LAST, NEXT))
                        && NEXT.equals(returned.command("state").getString("value"))
                        && successor.command("state").getInteger("pending") == 0,
                        "Expected the acknowledged write at both replicas after the recovered writes");
            }
        }
        System.out.println("Persistent cache failover verified: readiness gate, ordered outbox recovery and new write");
    }

    private static void verifyJournal(Path storage) throws IOException {
        try (var files = Files.walk(storage)) {
            Path journal = files.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".wal"))
                    .findFirst().orElseThrow(() -> new IOException("Missing former primary journal in " + storage));
            long bytes = Files.size(journal);
            require(bytes > 0, "Expected a nonempty former primary journal");
            System.out.printf("Crashed primary left a %d-byte journal%n", bytes);
        }
    }

    private static JsonObject awaitState(Node node, String description, Predicate<JsonObject> condition)
            throws Exception {
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        JsonObject state;
        do {
            state = node.command("state");
            if (condition.test(state)) {
                return state;
            }
            Thread.sleep(100);
        } while (System.nanoTime() < end);
        throw new IOException("Timed out waiting to " + description + ". Last state: " + state.encode() + ". See " + node.log);
    }

    private static void require(boolean correct, String message) {
        if (!correct) {
            throw new IllegalStateException(message);
        }
    }

    private static int loopbackPort() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName(FailoverCacheNode.HOST))) {
            return socket.getLocalPort();
        }
    }

    private static final class Node implements AutoCloseable {

        private final Path log;
        private final Process process;
        private final BufferedWriter input;
        private final BlockingQueue<String> reports = new LinkedBlockingQueue<>();
        private final Thread logReader;
        private final String id;
        private final String durableId;
        private boolean crashed;

        private Node(Path run, int discoveryPort, String name, String logName) throws Exception {
            log = run.resolve(logName + ".log");
            String java = Path.of(System.getProperty("java.home"), "bin",
                    System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java").toString();
            process = new ProcessBuilder(java, "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                    "-Dio.netty.eventLoopThreads=2", "-cp", System.getProperty("java.class.path"),
                    FailoverCacheNode.class.getName(), name, run.getFileName().toString(),
                    Integer.toString(discoveryPort), Integer.toString(loopbackPort()),
                    run.resolve(name + "-data").toString()).redirectErrorStream(true).start();
            input = process.outputWriter(StandardCharsets.UTF_8);
            logReader = Thread.ofVirtual().start(this::readOutput);
            try {
                var ready = response();
                id = ready.getString("id");
                durableId = ready.getString("durableId");
                require(id != null && durableId != null, "Missing node identity. See " + log);
            } catch (Exception failure) {
                try {
                    close();
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        private void readOutput() {
            try (var lines = process.inputReader(StandardCharsets.UTF_8); var output = Files.newBufferedWriter(log)) {
                String line;
                while ((line = lines.readLine()) != null) {
                    output.write(line);
                    output.newLine();
                    output.flush();
                    if (line.startsWith(FailoverCacheNode.REPORT)) {
                        reports.add(line.substring(FailoverCacheNode.REPORT.length()));
                    }
                }
            } catch (IOException error) {
                reports.add(new JsonObject().put("error", error.toString()).encode());
            } finally {
                reports.add(new JsonObject().put("error", "Node closed its output").encode());
            }
        }

        private JsonObject command(String operation) throws Exception {
            return command(operation, null);
        }

        private JsonObject command(String operation, String value) throws Exception {
            input.write(new JsonObject().put("op", operation).put("value", value).encode());
            input.newLine();
            input.flush();
            return response();
        }

        private JsonObject response() throws Exception {
            String report = reports.poll(20, TimeUnit.SECONDS);
            if (report == null) {
                throw new IOException("No response from cache node. See " + log);
            }
            var result = new JsonObject(report);
            if (result.getString("error") != null) {
                throw new IOException(result.getString("error") + ". See " + log);
            }
            return result;
        }

        private void crash() throws Exception {
            require(process.isAlive(), "The original primary exited before the planned crash. See " + log);
            terminate();
            crashed = true;
        }

        private void terminate() throws Exception {
            if (!process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)) {
                throw new IOException("Cache node did not terminate. See " + log);
            }
        }

        @Override
        public void close() throws Exception {
            try {
                input.close();
                if (!process.waitFor(15, TimeUnit.SECONDS) || (!crashed && process.exitValue() != 0)) {
                    throw new IOException("Cache node did not stop cleanly. See " + log);
                }
                if (!logReader.join(Duration.ofSeconds(5))) {
                    throw new IOException("Cache node log did not close. See " + log);
                }
            } finally {
                if (process.isAlive()) {
                    terminate();
                }
            }
        }
    }
}
