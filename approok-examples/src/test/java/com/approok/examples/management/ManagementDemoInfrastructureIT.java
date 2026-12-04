package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonObject;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Api;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Cluster;

class ManagementDemoInfrastructureIT {
    private static final List<String> ROLES = List.of("discovery", "eventbus", "auth", "orders", "inventory", "gateway", "management");
    private static final long SECOND = 1000;
    private static final String READ_RATE = "CACHE_READS_PER_SECOND";
    private static final String WRITE_RATE = "CACHE_WRITES_PER_SECOND";

    @Test
    void reportsRealCacheReadAndWriteRatesAlongsideStorageSeries(@TempDir Path scratch) throws Exception {
        var config = config(scratch, true, true);
        config.getJsonObject("infrastructureHistory").put("cacheRatesEnabled", true).put("queueRatesEnabled", true).put("queueWorkerHistoryEnabled", true);
        var ratesOnly = config(scratch, false, false);
        ratesOnly.getJsonObject("infrastructureHistory").put("cacheRatesEnabled", true);
        try (var cluster = new Cluster(scratch, Map.of(), config,
                Map.of("inventory", ratesOnly, "auth", config(scratch, false, true)), ROLES)) {
            try (var api = cluster.setup(cluster.firstRun)) {
                assertEquals(401, api.fetch("infrastructure/history?kind=CACHE", false).statusCode());
                await("caller settings for enabled and disabled nodes", () -> {
                    var capabilities = get(api, "kind=CACHE");
                    assertTrue(capabilities.getJsonObject("settings").getBoolean("cacheRatesEnabled"));
                    var nodes = capabilities.getJsonArray("nodes").streamAsJsonObject().toList();
                    return callerState(nodes, "inventory", true) && callerState(nodes, "auth", false) ? true : null;
                });
                String caller = await("caller resource", () -> id(get(api, "kind=CACHE"), DemoQueues.BACKING_CACHE, "CALLER"));
                String storage = await("storage resource", () -> id(get(api, "kind=CACHE"), DemoQueues.BACKING_CACHE, "LOCAL"));
                assertFalse(storage.equals(caller));
                var reads = await("positive QueueWorker backing-cache reads", () -> positive(api, caller, READ_RATE));
                var writes = await("positive QueueWorker backing-cache writes", () -> positive(api, caller, WRITE_RATE));
                assertTrue(reads.getDouble("observedSeconds") > 0);
                assertTrue(writes.getDouble("observedSeconds") > 0);
                assertTrue(values(recent(api, "CACHE", storage), READ_RATE).isEmpty());
                assertTrue(values(recent(api, "CACHE", caller), "CACHE_ENTRIES").isEmpty());
                assertTrue(api.health().getJsonObject("configuration").getJsonObject("infrastructureHistory").getBoolean("cacheRatesEnabled"));
                assertTrue(get(api, "kind=QUEUE").getJsonObject("settings").getBoolean("queueRatesEnabled"));
                String queue = await("caller queue resource", () -> id(get(api, "kind=QUEUE"), DemoQueues.INBOX, "CALLER"));
                String depth = await("queue depth resource", () -> id(get(api, "kind=QUEUE"), DemoQueues.INBOX, "LOCAL"));
                assertFalse(depth.equals(queue));
                var enqueues = await("accepted orders", () -> positive(api, "QUEUE", queue, "QUEUE_ENQUEUE_PER_SECOND"));
                var dequeues = await("removed orders", () -> positive(api, "QUEUE", queue, "QUEUE_DEQUEUE_PER_SECOND"));
                assertTrue(values(recent(api, "QUEUE", queue), "QUEUE_WAITING").isEmpty());
                assertTrue(values(recent(api, "QUEUE", depth), "QUEUE_ENQUEUE_PER_SECOND").isEmpty());
                System.out.printf("Cache rates Management=%d roles=%d cache=%s node=eventbus reads=%.3f/s writes=%.3f/s%n",
                        cluster.base + 5, ROLES.size(), DemoQueues.BACKING_CACHE, reads.getDouble("average"), writes.getDouble("average"));
                System.out.printf("Queue rates Management=%d queue=%s node=eventbus enqueue=%.3f/s dequeue=%.3f/s%n",
                        cluster.base + 5, DemoQueues.INBOX, enqueues.getDouble("average"), dequeues.getDouble("average"));
                String worker = await("QueueWorker history resource", () -> id(get(api, "kind=QUEUE"), DemoQueues.WORKER, "WORKER"));
                await("positive QueueWorker waiting and running gauges", () -> positive(api, "QUEUE", worker, "QUEUE_WORKER_WAITING") != null
                        && positive(api, "QUEUE", worker, "QUEUE_WORKER_RUNNING") != null ? true : null);
                var recorded = await("real completed and failed executions with positive p95", () -> workerOutcomes(api, worker));
                System.out.printf("QueueWorker history Management=%d waiting/running present, completed=%d failed=%d p95≤%d ms%n",
                        cluster.base + 5, recorded.getLong("completed"), recorded.getLong("failed"), recorded.getInteger("p95"));
            }
        }
    }

    @Test
    void observesRealQueueAndCacheAndReopensClosedBucketsAfterManagementRestart(@TempDir Path scratch) throws Exception {
        var config = config(scratch, true, true);
        try (var cluster = new Cluster(scratch, Map.of(), config,
                Map.of("auth", config(scratch, true, false), "inventory", config(scratch, false, true)), ROLES)) {
            String queue;
            long oldStart;
            JsonObject saved;
            try (var api = cluster.setup(cluster.firstRun)) {
                assertEquals(401, api.fetch("infrastructure/history?kind=QUEUE", false).statusCode());
                var queueSettings = await("independent queue settings", () -> capabilities(api, "QUEUE", "enabled", "disabled"));
                await("independent cache settings", () -> capabilities(api, "CACHE", "disabled", "enabled"));
                queue = await("real example QueueCache", () -> id(get(api, "kind=QUEUE"), DemoQueues.INBOX));
                var cache = await("real example backing cache", () -> id(get(api, "kind=CACHE"), DemoQueues.BACKING_CACHE));
                assertEquals(400, api.fetch("infrastructure/history?kind=QUEUE&id=" + queue + "&fromMs=1&toMs=2000&resolutionSeconds=2", true).statusCode());
                assertTrue(queueSettings.getJsonObject("settings").getBoolean("queuesEnabled"));
                assertTrue(api.health().getJsonObject("infrastructureHistory").getJsonObject("storage").getLong("usedBytes", 0) > 0);
                assertFalse(api.fetch("telemetry/health", true).body().contains("private-infra-store"));
                var queueValues = await("varying queue depth", () -> varying(api, "QUEUE", queue, "QUEUE_WAITING"));
                var cacheValues = await("varying cache size", () -> varying(api, "CACHE", cache, "CACHE_ENTRIES"));
                saved = await("closed six-second rollup", () -> compareRollup(api, queue));
                oldStart = saved.getLong("start");
                System.out.printf("Infrastructure demo Management=%d roles=%d queue waiting=%s cache entries=%s rollup average=%.3f count=%d%n",
                        cluster.base + 5, ROLES.size(), queueValues, cacheValues, saved.getDouble("average"), saved.getLong("count"));
            }
            var restarted = cluster.restartManagement(config);
            long reopened = System.currentTimeMillis();
            try (var api = cluster.open(restarted)) {
                var prior = values(history(api, "QUEUE", queue, oldStart, oldStart + 6000, 6), "QUEUE_WAITING").getFirst();
                assertEquals(saved.getLong("count"), prior.getLong("count"));
                assertEquals(saved.getDouble("average"), prior.getDouble("average"));
                await("new QueueCache samples from the live node after Management restart", () ->
                        values(recent(api, "QUEUE", queue), "QUEUE_WAITING").stream().anyMatch(value -> value.getLong("measuredAt") > reopened) ? true : null);
            }
        }
    }

    private static JsonObject config(Path scratch, boolean queues, boolean caches) {
        var config = new JsonObject("""
                {"schemaVersion":1,"infrastructureHistory":{"queuesEnabled":%s,"cachesEnabled":%s,
                  "sampleIntervalMs":1000,"maxResourcesPerNode":32,"storage":{"enabled":true,"pollIntervalMs":800,
                  "maxSeries":256,"maxDiskBytes":4194304,"tiers":[
                    {"resolutionSeconds":2,"retentionSeconds":42},
                    {"resolutionSeconds":6,"retentionSeconds":120},
                    {"resolutionSeconds":18,"retentionSeconds":300}]
                }}}
                """.formatted(queues, caches));
        config.getJsonObject("infrastructureHistory").getJsonObject("storage")
                .put("directory", scratch.resolve("private-infra-store").toString());
        return config;
    }

    private static JsonObject capabilities(Api api, String kind, String auth, String inventory) throws Exception {
        var settings = get(api, "kind=" + kind);
        var nodes = settings.getJsonArray("nodes").streamAsJsonObject().toList();
        return nodeState(nodes, "auth", auth) && nodeState(nodes, "inventory", inventory) ? settings : null;
    }

    private static boolean nodeState(List<JsonObject> nodes, String name, String state) {
        return nodes.stream().anyMatch(node -> node.getString("name").equals(name) && node.getString("state").equals(state));
    }

    private static String id(JsonObject capabilities, String name) {
        return id(capabilities, name, "LOCAL");
    }

    private static String id(JsonObject capabilities, String name, String placement) {
        return capabilities.getJsonArray("resources").streamAsJsonObject().map(choice -> choice.getJsonObject("resource"))
                .filter(resource -> resource.getString("name").equals(name) && resource.getString("nodeName").equals("eventbus")
                        && resource.getString("placement").equals(placement))
                .map(resource -> resource.getString("id")).findFirst().orElse(null);
    }

    private static boolean callerState(List<JsonObject> nodes, String name, boolean enabled) {
        return nodes.stream().anyMatch(node -> node.getString("name").equals(name)
                && Boolean.valueOf(enabled).equals(node.getBoolean("cacheRatesEnabled")));
    }

    private static JsonObject positive(Api api, String id, String metric) throws Exception {
        return positive(api, "CACHE", id, metric);
    }

    private static JsonObject positive(Api api, String kind, String id, String metric) throws Exception {
        return values(recent(api, kind, id), metric).stream().filter(value -> value.getDouble("average") > 0).findFirst().orElse(null);
    }

    private static JsonObject workerOutcomes(Api api, String id) throws Exception {
        var history = recent(api, "QUEUE", id);
        assertFalse(history.getJsonObject("resource").getString("instanceId", "").isEmpty());
        var rows = history.getJsonArray("buckets").streamAsJsonObject().map(bucket -> bucket.getJsonObject("worker"))
                .filter(value -> value != null).toList();
        long completed = rows.stream().mapToLong(row -> row.getLong("completed")).sum();
        long failed = rows.stream().mapToLong(row -> row.getLong("failed")).sum();
        int p95 = rows.stream().mapToInt(row -> row.getInteger("executionP95Ms", 0)).max().orElse(0);
        return completed > 0 && failed > 0 && p95 > 0 ? new JsonObject().put("completed", completed).put("failed", failed).put("p95", p95) : null;
    }

    private static List<Double> varying(Api api, String kind, String id, String metric) throws Exception {
        var last = values(recent(api, kind, id), metric).stream().map(point -> point.getDouble("last")).distinct().sorted().toList();
        return last.size() > 1 && last.getLast() > 0 ? last : null;
    }

    private static JsonObject compareRollup(Api api, String queue) throws Exception {
        long to = Math.floorDiv(System.currentTimeMillis() - 3000, 6000) * 6000;
        long from = to - 6000;
        var fine = values(history(api, "QUEUE", queue, from, to, 2), "QUEUE_WAITING");
        var coarse = values(history(api, "QUEUE", queue, from, to, 6), "QUEUE_WAITING");
        if (fine.size() < 2 || coarse.isEmpty()) return null;
        long count = fine.stream().mapToLong(value -> value.getLong("count")).sum();
        double sum = fine.stream().mapToDouble(value -> value.getDouble("average") * value.getLong("count")).sum();
        var last = fine.stream().max(Comparator.comparingLong(value -> value.getLong("measuredAt"))).orElseThrow();
        var rollup = coarse.getFirst();
        assertEquals(count, rollup.getLong("count"));
        assertEquals(sum / count, rollup.getDouble("average"), 0.00001);
        assertEquals(last.getDouble("last"), rollup.getDouble("last"));
        return rollup.put("start", from);
    }

    private static JsonObject recent(Api api, String kind, String id) throws Exception {
        long to = Math.floorDiv(System.currentTimeMillis(), 2 * SECOND) * 2 * SECOND + 2 * SECOND;
        return history(api, kind, id, to - 36 * SECOND, to, 2);
    }

    private static List<JsonObject> values(JsonObject history, String metric) {
        return history.getJsonArray("buckets").streamAsJsonObject().map(point -> point.getJsonObject("metrics").getJsonObject(metric))
                .filter(value -> value != null).toList();
    }

    private static JsonObject history(Api api, String kind, String id, long from, long to, int width) throws Exception {
        return get(api, "kind=" + kind + "&id=" + id + "&fromMs=" + from + "&toMs=" + to + "&resolutionSeconds=" + width);
    }

    private static JsonObject get(Api api, String query) throws Exception {
        var reply = api.fetch("infrastructure/history?" + query, true);
        assertEquals(200, reply.statusCode());
        assertFalse(reply.body().contains("private-infra-store"));
        return new JsonObject(reply.body());
    }

    private static <T> T await(String label, Callable<T> condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(55).toNanos();
        while (System.nanoTime() < deadline) {
            var result = condition.call();
            if (result != null) return result;
            Thread.sleep(250);
        }
        return fail("Timed out waiting for " + label);
    }
}
