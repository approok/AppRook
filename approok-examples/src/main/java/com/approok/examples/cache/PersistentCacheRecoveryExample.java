package com.approok.examples.cache;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.query.eval.EvalResult;
import com.approok.cache.query.expr.CacheQuery;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.CacheMode;
import com.approok.core.type.DiscoveryType;
import com.approok.examples.support.ExampleSupport;

/** Demonstrates disk-backed cache recovery across two independent AppRook JVMs. */
public final class PersistentCacheRecoveryExample {

    private static final String CLUSTER_NAME = "cache-recovery-example";
    private static final String STORE_NAME = "inventory-store";
    private static final String CACHE_NAME = "stock";
    private static final String REPORT = "CACHE_RECOVERY_RESULT ";

    private PersistentCacheRecoveryExample() {
    }

    /**
     * Starts the writer, waits for it to stop and verifies its journal on disk. Then
     * opens the same named cache in a fresh JVM and checks the recovered query and identity.
     *
     * @param args unused command-line arguments
     * @throws Exception if a node, its cache operations or results cannot be verified
     */
    public static void main(String[] args) throws Exception {
        if (args.length != 0) {
            throw new IllegalArgumentException("Run PersistentCacheRecoveryExample without arguments");
        }

        Path runDirectory = Files.createTempDirectory("approok-cache-recovery-");
        Path storage = Files.createDirectory(runDirectory.resolve("cache"));
        var inventory = new JsonObject().put("pencils", 3).put("notebooks", 12);
        System.out.println("Cache recovery run directory: " + runDirectory);

        JsonObject written = runNode("write", runDirectory, storage, inventory);
        verifyRows(written, inventory);
        Path journal;
        try (var files = Files.walk(storage)) {
            journal = files.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".wal"))
                    .findFirst().orElseThrow(() -> new IOException("The writer did not leave a cache journal"));
        }
        long journalBytes = Files.size(journal);
        if (journalBytes == 0) {
            throw new IOException("The writer left an empty cache journal");
        }
        System.out.println("Writer stopped. Cache journal has " + journalBytes + " bytes: " + journal);

        JsonObject recovered = runNode("recover", runDirectory, storage, null);
        verifyRows(recovered, inventory);
        String identity = written.getString("replicationIdentity");
        String writerId = written.getString("nodeId");
        String recoveredId = recovered.getString("nodeId");
        if (writerId == null || recoveredId == null || writerId.equals(recoveredId)
                || identity == null || !identity.equals(recovered.getString("replicationIdentity"))) {
            throw new IllegalStateException("Expected a new runtime node ID with the original durable identity");
        }
        System.out.println("Recovered query without cache writes: " + recovered.getJsonObject("rows").encode());
        System.out.println("Persistent cache recovery verified across two JVMs");
    }

    private static JsonObject runNode(String phase, Path runDirectory, Path storage, JsonObject seed) throws Exception {
        Path bin = Path.of(System.getProperty("java.home"), "bin");
        Path java = bin.resolve(System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        Path log = runDirectory.resolve(phase + ".log");
        Process process = new ProcessBuilder(java.toString(), "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", System.getProperty("java.class.path"), StoreNode.class.getName(), phase, storage.toString())
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            // Only the writer receives the fixture. The restarted reader sees the storage path.
            try (var input = process.outputWriter(StandardCharsets.UTF_8)) {
                if (seed != null) {
                    input.write(seed.encode());
                    input.newLine();
                }
            }
            if (!process.waitFor(30, TimeUnit.SECONDS)) {
                throw new IOException(phase + " node did not exit within 30 seconds. See " + log);
            }
            if (process.exitValue() != 0) {
                throw new IOException(phase + " node exited with status " + process.exitValue() + ". See " + log);
            }
            return Files.readString(log).lines().filter(line -> line.startsWith(REPORT)).findFirst()
                    .map(line -> new JsonObject(line.substring(REPORT.length())))
                    .orElseThrow(() -> new IOException("Missing cache result. See " + log));
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }

    private static void verifyRows(JsonObject result, JsonObject expected) {
        if (result.getInteger("totalInStore", -1) != expected.size()
                || !expected.toMap().equals(result.getJsonObject("rows").toMap())) {
            throw new IllegalStateException("Unexpected inventory query result: " + result.encode());
        }
    }

    /** Entry point for one isolated cache node owned by the example launcher. */
    public static final class StoreNode {

        private StoreNode() {
        }

        /**
         * Runs one writer or recovery node and prints the queried rows after releasing the journal.
         *
         * @param args launch phase and durable cache directory supplied by the parent JVM
         */
        public static void main(String[] args) {
            int exit = 0;
            try {
                if (args.length != 2 || !("write".equals(args[0]) || "recover".equals(args[0]))) {
                    throw new IllegalArgumentException("Expected a launch phase and storage directory");
                }
                boolean write = "write".equals(args[0]);
                JsonObject seed = null;
                if (write) {
                    try (var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
                        seed = new JsonObject(input.readLine());
                    }
                }
                System.out.println(REPORT + queryNode(Path.of(args[1]), seed).encode());
            } catch (Exception failure) {
                failure.printStackTrace(System.err);
                exit = 1;
            }
            // Application shutdown releases the journal before the dedicated JVM exits.
            System.exit(exit);
        }

        private static JsonObject queryNode(Path storage, JsonObject seed) throws Exception {
            var runtime = ExampleSupport.runtimeConfig();
            runtime.setCachePersistenceDirectory(storage.toString());
            var app = new EventBusApplication(STORE_NAME, runtime);
            var discovery = new DiscoveryConfig(SocketAddress.inetSocketAddress(0, "127.0.0.1"))
                    .setDiscoveryType(DiscoveryType.TCP);
            discovery.getServerConfig().setWorkerThreads(1);
            var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(0, "127.0.0.1"));
            communication.getServerConfig().setWorkerThreads(1);
            app.setClusterConfig(new ClusterConfig(CLUSTER_NAME).setDiscoverySpiConfig(discovery)
                    .setCommunicationSpiConfig(communication));

            try (AutoCloseable stopLoops = () -> ExampleSupport.shutdown(app)) {
                ExampleSupport.deploy(app);
                try (AutoCloseable stopNode = () -> ExampleSupport.<Void>await(app::stopApplication)) {
                    var config = new CacheConfig<Integer>(CACHE_NAME)
                            .setCacheMode(CacheMode.PARTITIONED)
                            .setStoreGroup(CacheGroup.nodeName(STORE_NAME));
                    config.setValueType(Integer.class);
                    var opened = Promise.<Cache<Integer>>promise();
                    app.caching().createOrGetCache(config, opened::complete);
                    var cache = ExampleSupport.await(opened.future());
                    if (seed != null) {
                        for (var row : seed) {
                            ExampleSupport.await(cache.put(row.getKey(), (Integer) row.getValue()));
                        }
                    }

                    var result = ExampleSupport.<EvalResult<Integer>>await(
                            reply -> cache.query(CacheQuery.all(), reply));
                    var rows = new JsonObject();
                    result.getEntries().forEach(row -> rows.put((String) row.getKey(), row.getValue()));
                    return new JsonObject().put("nodeId", app.id())
                            .put("replicationIdentity", app.getCacheReplicationIdentity())
                            .put("totalInStore", result.getTotalInStore())
                            .put("rows", rows);
                }
            }
        }
    }
}
