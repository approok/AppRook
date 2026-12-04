package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Api;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Cluster;

class ManagementDemoResourceHistoryIT {
    private static final int WIDTH = 15;
    private static final List<String> ROLES = List.of("discovery", "eventbus", "auth", "orders", "inventory", "gateway", "management");
    private static final List<String> METRICS = List.of("JVM_CPU", "HEAP_USED", "HEAP_COMMITTED", "HEAP_MAX", "ENV_CPU", "RAM_USED", "RAM_TOTAL");

    @Test
    void realGcPausesRollUpAndSurviveManagementRestart(@TempDir Path scratch) throws Exception {
        var shared = gcProfile(scratch, true, true);
        var roles = Map.of("auth", gcProfile(scratch, false, true), "inventory", gcProfile(scratch, true, false));
        try (var cluster = new Cluster(scratch, Map.of("APPROOK_DEMO_GC_EXERCISE", "orders"), shared, roles, ROLES)) {
            String orders;
            JsonObject saved;
            try (var api = cluster.setup(cluster.firstRun)) {
                var nodes = await(() -> {
                    var reply = api.fetch("nodes/list", true);
                    assertEquals(200, reply.statusCode());
                    var value = new JsonObject(reply.body()).getJsonArray("nodes");
                    return value.size() == ROLES.size() ? value : null;
                });
                orders = nodeId(nodes, "orders");
                String inventory = nodeId(nodes, "inventory");
                String auth = nodeId(nodes, "auth");
                assertEquals(401, api.fetch("nodes/resource-history?nodeId=" + orders, false).statusCode());
                var gcConfig = api.health().getJsonObject("configuration").getJsonObject("resourceHistory").getJsonObject("gc");
                assertTrue(gcConfig.getBoolean("enabled"));
                assertEquals(120, gcConfig.getInteger("maxPendingSlices"));
                await(() -> "disabled".equals(recent(api, auth, System::currentTimeMillis).getJsonObject("source").getString("gcState")) ? true : null);
                await(() -> {
                    var history = recent(api, inventory, System::currentTimeMillis);
                    assertFalse(history.getJsonObject("source").getBoolean("jvm"));
                    return buckets(history).stream().filter(row -> row.getJsonObject("gc") != null)
                            .anyMatch(row -> row.getJsonObject("gc").getInteger("observedSeconds") > 0
                                    && row.getJsonObject("metrics").size() == 0) ? true : null;
                });
                saved = await(() -> {
                    long now = System.currentTimeMillis();
                    return buckets(recent(api, orders, () -> now)).stream().filter(row -> row.getLong("toMs") + 8000 < now
                            && row.getJsonObject("gc") != null && row.getJsonObject("gc").getLong("count", 0) > 0
                            && METRICS.stream().allMatch(row.getJsonObject("metrics")::containsKey)).findFirst().orElse(null);
                });
                long from = saved.getLong("fromMs");
                long to = saved.getLong("toMs");
                var coarse = saved.getJsonObject("gc");
                var fine = buckets(history(api, orders, from, to, 5)).stream().map(row -> row.getJsonObject("gc")).filter(java.util.Objects::nonNull).toList();
                assertEquals(coarse.getLong("count").longValue(), fine.stream().mapToLong(row -> row.getLong("count", 0)).sum());
                assertEquals(coarse.getDouble("totalMs"), fine.stream().mapToDouble(row -> row.getDouble("totalMs", 0)).sum(), 0.000001);
                assertEquals(coarse.getDouble("longestMs"), fine.stream().mapToDouble(row -> row.getDouble("longestMs", 0)).max().orElseThrow(), 0.000001);
                assertEquals(coarse.getInteger("observedSeconds").intValue(), fine.stream().mapToInt(row -> row.getInteger("observedSeconds")).sum());
                assertTrue(coarse.getDouble("totalMs") >= coarse.getDouble("longestMs") && coarse.getDouble("longestMs") > 0);
                assertEquals(coarse.toMap(), buckets(history(api, orders, from, to, WIDTH)).getFirst().getJsonObject("gc").toMap());
                System.out.printf("GC history HTTPS %d Orders pause count %d, total %.6f ms, longest %.6f ms%n", cluster.base + 5,
                        coarse.getLong("count"), coarse.getDouble("totalMs"), coarse.getDouble("longestMs"));
            }
            long restart = System.currentTimeMillis();
            try (var api = cluster.open(cluster.restartManagement(shared))) {
                var stored = buckets(history(api, orders, saved.getLong("fromMs"), saved.getLong("toMs"), WIDTH)).getFirst();
                assertEquals(saved.getJsonObject("gc").toMap(), stored.getJsonObject("gc").toMap());
                assertEquals(saved.getJsonObject("metrics").toMap(), stored.getJsonObject("metrics").toMap());
                await(() -> buckets(recent(api, orders, System::currentTimeMillis)).stream().anyMatch(row -> row.getLong("fromMs") >= restart
                        && row.getJsonObject("gc") != null && row.getJsonObject("gc").getInteger("observedSeconds") > 0) ? true : null);
            }
        }
    }

    @Test
    void sevenJvmHistoryAndManagementRestart(@TempDir Path scratch) throws Exception {
        var shared = profile(scratch, true);
        try (var cluster = new Cluster(scratch, Map.of(), shared, Map.of("auth", profile(scratch, false)), ROLES)) {
            String orders;
            String inventory;
            JsonObject saved;
            try (var api = cluster.setup(cluster.firstRun)) {
                var nodes = await(() -> {
                    var reply = api.fetch("nodes/list", true);
                    assertEquals(200, reply.statusCode());
                    var value = new JsonObject(reply.body()).getJsonArray("nodes");
                    return value.size() == ROLES.size() ? value : null;
                });
                orders = nodeId(nodes, "orders");
                inventory = nodeId(nodes, "inventory");
                String auth = nodeId(nodes, "auth");
                assertEquals(401, api.fetch("nodes/resource-history?nodeId=" + orders, false).statusCode());
                assertEquals(400, api.fetch("nodes/resource-history?nodeId=" + orders + "&fromMs=1", true).statusCode());
                var dashboard = await(() -> {
                    var health = api.health().getJsonObject("resourceHistory");
                    return health != null && health.encode().contains("lastSuccessfulAt") ? health : null;
                });
                assertFalse(dashboard.encode().contains(scratch.toString()));
                assertFalse(dashboard.encode().contains("node-resource-history"));
                await(() -> {
                    var result = recent(api, auth, System::currentTimeMillis);
                    if (!result.getJsonObject("source").getBoolean("jvm", false)) return null;
                    assertFalse(result.getJsonObject("source").getBoolean("environment", true));
                    var values = buckets(result);
                    assertTrue(values.stream().noneMatch(bucket -> bucket.getJsonObject("metrics").containsKey("ENV_CPU")
                            || bucket.getJsonObject("metrics").containsKey("RAM_TOTAL")));
                    return values.stream().anyMatch(bucket -> bucket.getJsonObject("metrics").containsKey("HEAP_USED")) ? true : null;
                });
                var other = await(() -> complete(recent(api, inventory, System::currentTimeMillis), Long.MAX_VALUE));
                checkRealValues("inventory", other);
                saved = await(() -> {
                    var now = System.currentTimeMillis();
                    return complete(recent(api, orders, () -> now), now - 3000);
                });
                checkRealValues("orders", saved);
            }
            var restartedAt = System.currentTimeMillis();
            var run = cluster.restartManagement(shared);
            try (var api = cluster.open(run)) {
                long start = saved.getLong("fromMs");
                long end = saved.getLong("toMs");
                var reopened = history(api, orders, start, end, WIDTH);
                assertEquals(saved.getJsonObject("metrics").toMap(), buckets(reopened).getFirst().getJsonObject("metrics").toMap(),
                        "Reopening and re-polling preserves closed aggregates");
                await(() -> {
                    var recent = recent(api, orders, System::currentTimeMillis);
                    return buckets(recent).stream().map(point -> point.getJsonObject("metrics").getJsonObject("HEAP_USED"))
                            .anyMatch(value -> value != null && value.getLong("measuredAt") > restartedAt) ? true : null;
                });
                await(() -> System.currentTimeMillis() >= end + 16000 ? true : null);
                var fine = history(api, orders, start, end, 5);
                assertTrue(buckets(fine).stream().allMatch(bucket -> bucket.getJsonObject("metrics").size() == 0));
                assertTrue(buckets(history(api, orders, start, end, WIDTH)).getFirst().getJsonObject("metrics").size() > 0);

                cluster.stop("orders");
                Path ordersRun = Files.createDirectory(scratch.resolve("orders-restarted"));
                cluster.start("orders", ordersRun, shared);
                var replacement = await(() -> {
                    var nodes = new JsonObject(api.fetch("nodes/list", true).body()).getJsonArray("nodes");
                    return nodes.streamAsJsonObject().filter(n -> n.getString("name").equals("orders") && !orders.equals(n.getString("nodeId")))
                            .findFirst().map(n -> n.getString("nodeId")).orElse(null);
                });
                var result = await(() -> {
                    var current = recent(api, replacement, System::currentTimeMillis);
                    return current.getJsonArray("instances").streamAsJsonObject()
                            .anyMatch(instance -> orders.equals(instance.getString("nodeId")) && !instance.getBoolean("active", true))
                            && complete(current, Long.MAX_VALUE) != null ? current : null;
                });
                assertEquals(replacement, result.getJsonObject("source").getString("nodeId"));
                System.out.printf("Resource history seven JVMs HTTPS %d, Auth environment off, Management reopen + new sample, retention, Orders runtime replacement%n", cluster.base + 5);
            }
        }
    }

    private static void checkRealValues(String name, JsonObject point) {
        var metrics = point.getJsonObject("metrics");
        for (String metric : METRICS) {
            var value = metrics.getJsonObject(metric);
            assertTrue(value.getLong("count") > 0);
            assertTrue(value.getLong("measuredAt") >= point.getLong("fromMs") && value.getLong("measuredAt") < point.getLong("toMs"));
            assertTrue(value.getDouble("average") >= 0 && value.getDouble("average") <= value.getDouble("peak"));
            if (metric.endsWith("CPU")) assertTrue(value.getDouble("peak") <= 100);
        }
        double heap = metrics.getJsonObject("HEAP_USED").getDouble("last");
        double committed = metrics.getJsonObject("HEAP_COMMITTED").getDouble("last");
        double ram = metrics.getJsonObject("RAM_USED").getDouble("last");
        assertTrue(heap <= committed && committed <= metrics.getJsonObject("HEAP_MAX").getDouble("last"));
        assertTrue(ram <= metrics.getJsonObject("RAM_TOTAL").getDouble("last"));
        System.out.printf("%s JVM CPU %.2f%%, environment CPU %.2f%%, heap %.0f B, environment RAM %.0f B%n", name,
                metrics.getJsonObject("JVM_CPU").getDouble("last"), metrics.getJsonObject("ENV_CPU").getDouble("last"), heap, ram);
    }

    private static JsonObject profile(Path scratch, boolean environment) {
        return new JsonObject().put("schemaVersion", 1)
                .put("nodeResources", new JsonObject().put("jvmEnabled", true).put("environmentEnabled", environment).put("sampleIntervalMs", 2500))
                .put("resourceHistory", new JsonObject().put("enabled", true).put("directory", scratch.resolve("node-resource-history").toString())
                        .put("pollIntervalMs", 750).put("tiers", new JsonArray()
                                .add(new JsonObject().put("resolutionSeconds", 5).put("retentionSeconds", 15))
                                .add(new JsonObject().put("resolutionSeconds", WIDTH).put("retentionSeconds", 180))));
    }

    private static JsonObject gcProfile(Path scratch, boolean gc, boolean gauges) {
        var base = profile(scratch, true);
        if (!gauges) base.put("nodeResources", new JsonObject());
        var history = base.getJsonObject("resourceHistory").put("gc", new JsonObject().put("enabled", gc));
        history.getJsonArray("tiers").streamAsJsonObject().forEach(tier -> tier.put("retentionSeconds", 180));
        return base.put("resourceHistory", history);
    }

    private static String nodeId(JsonArray nodes, String name) {
        return nodes.streamAsJsonObject().filter(node -> name.equals(node.getString("name"))).findFirst().orElseThrow().getString("nodeId");
    }

    private static List<JsonObject> buckets(JsonObject history) { return history.getJsonArray("buckets").streamAsJsonObject().toList(); }

    private static JsonObject complete(JsonObject history, long closedBy) {
        return buckets(history).reversed().stream().filter(point -> point.getLong("toMs") <= closedBy
                && METRICS.stream().allMatch(point.getJsonObject("metrics")::containsKey)).findFirst().orElse(null);
    }

    private static JsonObject recent(Api api, String id, Supplier<Long> clock) throws Exception {
        long width = WIDTH * 1000L;
        long to = Math.floorDiv(clock.get(), width) * width + width;
        return history(api, id, to - width * 4, to, WIDTH);
    }

    private static JsonObject history(Api api, String id, long from, long to, int width) throws Exception {
        var reply = api.fetch("nodes/resource-history?nodeId=" + id + "&fromMs=" + from + "&toMs=" + to + "&resolutionSeconds=" + width, true);
        assertEquals(200, reply.statusCode());
        assertEquals("no-store", reply.headers().firstValue("Cache-Control").orElseThrow());
        assertFalse(reply.body().contains("directory"));
        return new JsonObject(reply.body());
    }

    private static <T> T await(Checked<T> condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(55).toNanos();
        do {
            T value = condition.get();
            if (value != null) return value;
            Thread.sleep(250);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Resource history condition timed out");
    }

    @FunctionalInterface
    private interface Checked<T> { T get() throws Exception; }
}
