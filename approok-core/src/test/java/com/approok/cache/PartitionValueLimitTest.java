package com.approok.cache;

import com.approok.core.async.Future;
import com.approok.core.type.CacheMode;
import com.fasterxml.jackson.annotation.JsonPropertyOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class PartitionValueLimitTest {
    private static final int LIMIT = 512 * 1024;
    @TempDir Path directory;

    @Test void oversizedStringsAndObjectsLeaveTheShardUnchanged() throws Exception {
        try (var fixture = new ReplicationFixture("primary", 64, directory)) {
            var cache = open(fixture);
            String atLimit = "x".repeat(LIMIT - 2); // ASCII plus the opening and closing JSON quotes.
            assertEquals("small", successful(cache.put("small-key", "small")));
            assertEquals(atLimit, successful(cache.put("boundary", atLimit)));
            assertEquals(atLimit, successful(cache.getAsync("boundary")));
            var marker = new Payload("before");
            successful(cache.put("marker", marker));
            assertTrue(marker.afterPayload);
            Path wal;
            try (var paths = Files.walk(directory)) {
                wal = paths.filter(path -> path.toString().endsWith(".partition.wal")).findFirst().orElseThrow();
            }
            byte[] before = Files.readAllBytes(wal);

            assertOversized(cache.put("small-key", "x".repeat(LIMIT - 1)));
            var oversized = new Payload("x".repeat(LIMIT * 2));
            assertOversized(cache.put("boundary", oversized));
            assertFalse(oversized.afterPayload, "Serialization must stop inside the oversized property");
            assertArrayEquals(before, Files.readAllBytes(wal));
            assertEquals("small", successful(cache.getAsync("small-key")));
            assertEquals(atLimit, successful(cache.getAsync("boundary")));

            var next = new Payload("after");
            successful(cache.put("marker", next));
            assertSame(marker.worker, next.worker, "The same placement worker continues to serialize values");
        }
    }

    @Test void boundedEncodingSurvivesAConstrainedHeap() throws Exception {
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path output = directory.resolve("heap-probe.log");
        Process probe = new ProcessBuilder(java, "-Xmx48m", "-XX:+ExitOnOutOfMemoryError", "-cp", classpath,
                HeapProbe.class.getName(), directory.toString()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(probe.waitFor(20, TimeUnit.SECONDS), () -> diagnostics(output));
            assertEquals(0, probe.exitValue(), () -> diagnostics(output));
        } finally {
            if (probe.isAlive()) probe.destroyForcibly();
        }
    }

    public static final class HeapProbe {
        public static void main(String[] args) throws Exception {
            try (var fixture = new ReplicationFixture("primary", 64, Path.of(args[0]))) {
                var cache = open(fixture);
                var marker = new Payload("before");
                successful(cache.put("marker", marker));
                assertOversized(cache.put("oversized", "x".repeat(24 * 1024 * 1024)));
                assertNull(successful(cache.getAsync("oversized")));
                var next = new Payload("after");
                successful(cache.put("marker", next));
                assertSame(marker.worker, next.worker);
            }
        }
    }

    @JsonPropertyOrder({"payload", "afterPayload"})
    public static final class Payload {
        private final String payload;
        private volatile boolean afterPayload;
        private volatile Thread worker;

        Payload(String payload) { this.payload = payload; }

        public String getPayload() { worker = Thread.currentThread(); return payload; }

        public String getAfterPayload() { afterPayload = true; return "end"; }
    }

    private static PartitionedCache<Object> open(ReplicationFixture fixture) throws InterruptedException {
        var config = new CacheConfig<Object>("inventory").setCacheMode(CacheMode.PARTITIONED)
                .setPartitioning(new PartitioningConfig().setEnabled(true).setPartitionCount(1)
                        .setMinStoreNodes(1).setCopiesPerPartition(1)
                        .setLayoutAuthorityIdentity(fixture.context.getCacheReplicationIdentity()));
        successful(fixture.caching.publishPartitionPlacement(config));
        successful(fixture.caching.preparePartitionStore(config, 0));
        return successful(fixture.caching.openPartitionedCache(config, Object.class));
    }

    private static void assertOversized(Future<?> future) throws InterruptedException {
        await(future);
        assertTrue(future.failed());
        assertEquals("JSON value exceeds the 524288-byte limit", future.cause().getMessage());
    }

    private static <T> T successful(Future<T> future) throws InterruptedException {
        await(future);
        assertTrue(future.succeeded(), () -> String.valueOf(future.cause()));
        return future.result();
    }

    private static void await(Future<?> future) throws InterruptedException {
        var callbacks = new AtomicInteger();
        var done = new CountDownLatch(1);
        future.onComplete(result -> {
            callbacks.incrementAndGet();
            done.countDown();
        });
        assertTrue(done.await(10, TimeUnit.SECONDS), "Partition operation did not complete");
        assertEquals(1, callbacks.get());
    }

    private static String diagnostics(Path output) {
        try { return Files.readString(output); }
        catch (Exception error) { return error.toString(); }
    }
}
