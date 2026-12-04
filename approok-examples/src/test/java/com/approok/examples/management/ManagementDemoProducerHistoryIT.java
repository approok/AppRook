package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Api;
import com.approok.examples.management.ManagementDemoTelemetryHealthIT.Cluster;

class ManagementDemoProducerHistoryIT {
    private static final List<String> ROLES = List.of("discovery", "eventbus", "auth", "orders", "inventory", "gateway", "management");
    private static final Duration TIMEOUT = Duration.ofSeconds(8);
    private static final String DEPTH = "PRODUCER_QUEUE_DEPTH";
    private static final String CAPACITY = "PRODUCER_QUEUE_CAPACITY";
    private static final String SUBMITTED = "PRODUCER_SUBMITTED_PER_SECOND";
    private static final String DROPPED = "PRODUCER_DROPPED_PER_SECOND";

    @Test void recordsRealQueuePressureFlushAndANewRuntime(@TempDir Path scratch) throws Exception {
        var config = config(scratch, true);
        var slow = new JsonObject(config.encode()).put("producer", new JsonObject().put("flushIntervalMs", 16000)
                .put("maxPoolSize", 2).put("flushBatchSize", 2).put("maxPendingBytes", 2048)
                .put("enabledTypes", new JsonArray(List.of("HTTP"))));
        try (var cluster = new Cluster(scratch, Map.of(), config, Map.of("orders", slow, "auth", config(scratch, false)), ROLES);
                var api = cluster.setup(cluster.firstRun); var http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()) {
            assertEquals(401, api.fetch("infrastructure/history?kind=PRODUCER", false).statusCode());
            var prior = await("active Orders producer", () -> orders(api, null));
            var priorId = prior.getString("id");
            await("idle observations with measured zero and a missing bucket", () -> {
                var buckets = buckets(api, priorId);
                boolean measuredZero = values(buckets, SUBMITTED).stream().anyMatch(metric -> metric.getDouble("average") == 0);
                boolean missing = buckets.streamAsJsonObject().anyMatch(bucket -> bucket.getJsonObject("metrics").toMap().isEmpty());
                return measuredZero && missing ? true : null;
            });
            var orderStatus = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + (cluster.base + 3) + "/orders/status"))
                    .timeout(TIMEOUT).GET().build();
            for (int i = 0; i < 15; i++) assertEquals(200, http.send(orderStatus, HttpResponse.BodyHandlers.discarding()).statusCode());

            var full = await("full queue, positive drops and later submission", () -> {
                var buckets = buckets(api, priorId);
                var drops = values(buckets, DROPPED).stream().mapToDouble(metric -> metric.getDouble("peak")).max().orElse(0);
                var submitted = values(buckets, SUBMITTED).stream().mapToDouble(metric -> metric.getDouble("peak")).max().orElse(0);
                var depth = values(buckets, DEPTH);
                long fullAt = depth.stream().filter(metric -> metric.getDouble("peak") == 2)
                        .mapToLong(metric -> metric.getLong("measuredAt")).min().orElse(0);
                boolean capacity = values(buckets, CAPACITY).stream().allMatch(metric -> metric.getDouble("last") == 2);
                boolean drained = fullAt > 0 && depth.stream().anyMatch(metric -> metric.getLong("measuredAt") > fullAt && metric.getDouble("last") == 0);
                return capacity && drained && drops > 0 && submitted > 0
                        ? new JsonObject().put("dropPeak", drops).put("submittedPeak", submitted) : null;
            });
            var pressure = buckets(api, priorId);
            assertEquals(13.0, records(pressure, DROPPED), 0.001);
            assertEquals(2.0, records(pressure, SUBMITTED), 0.001);
            await("submitted Orders event reached the collector", () -> new JsonArray(api.fetch("telemetry/latest", true).body()).streamAsJsonObject()
                    .anyMatch(row -> "orders.status".equals(row.getString("id"))) ? true : null);
            assertTrue(api.health().getJsonObject("configuration").getJsonObject("infrastructureHistory").getBoolean("producerHistoryEnabled"));
            cluster.stop("orders");
            cluster.start("orders", cluster.firstRun, slow);
            var current = await("new producer runtime", () -> orders(api, priorId));
            assertFalse(prior.getString("nodeId").equals(current.getString("nodeId")));
            assertFalse(prior.getString("instanceId").equals(current.getString("instanceId")));
            assertTrue(values(buckets(api, priorId), DROPPED).stream().anyMatch(metric -> metric.getDouble("peak") > 0));
            await("measured idle on the new producer epoch", () -> {
                var rates = values(buckets(api, current.getString("id")), DROPPED);
                return !rates.isEmpty() && rates.stream().allMatch(metric -> metric.getDouble("peak") == 0) ? true : null;
            });
            System.out.printf("Producer history Management=%d Orders depth/capacity=2/2 drop peak=%.3f/s submitted peak=%.3f/s, older runtime retained%n",
                    cluster.base + 5, full.getDouble("dropPeak"), full.getDouble("submittedPeak"));
        }
    }

    private static JsonObject orders(Api api, String previousId) throws Exception {
        var data = get(api, "");
        assertTrue(data.getJsonObject("settings").getBoolean("producerHistoryEnabled"));
        var disabled = data.getJsonArray("nodes").streamAsJsonObject()
                .anyMatch(value -> "auth".equals(value.getString("name")) && "disabled".equals(value.getString("state")));
        if (!disabled) return null;
        return data.getJsonArray("resources").streamAsJsonObject().filter(value -> value.getBoolean("active"))
                .map(value -> value.getJsonObject("resource"))
                .filter(value -> "orders".equals(value.getString("nodeName")) && "PRODUCER".equals(value.getString("placement"))
                        && !value.getString("id").equals(previousId)).findFirst().orElse(null);
    }

    private static JsonArray buckets(Api api, String id) throws Exception {
        long to = Math.floorDiv(System.currentTimeMillis(), 2000) * 2000 + 2000;
        return get(api, "&id=" + id + "&fromMs=" + (to - 100_000) + "&toMs=" + to + "&resolutionSeconds=2").getJsonArray("buckets");
    }

    private static List<JsonObject> values(JsonArray buckets, String metric) {
        return buckets.streamAsJsonObject().map(bucket -> bucket.getJsonObject("metrics").getJsonObject(metric))
                .filter(value -> value != null).toList();
    }

    private static double records(JsonArray buckets, String metric) {
        return values(buckets, metric).stream().mapToDouble(value -> value.getDouble("average") * value.getDouble("observedSeconds")).sum();
    }

    private static JsonObject get(Api api, String query) throws Exception {
        var response = api.fetch("infrastructure/history?kind=PRODUCER" + query, true);
        assertEquals(200, response.statusCode());
        assertFalse(response.body().contains("private-producer-history"));
        return new JsonObject(response.body());
    }

    private static JsonObject config(Path scratch, boolean enabled) {
        var result = new JsonObject("""
                {"schemaVersion":1,"infrastructureHistory":{"producerHistoryEnabled":%s,
                  "sampleIntervalMs":1000,"storage":{"enabled":true,"pollIntervalMs":800,
                  "maxSeries":128,"maxDiskBytes":4194304,"tiers":[
                    {"resolutionSeconds":2,"retentionSeconds":120},
                    {"resolutionSeconds":6,"retentionSeconds":240},
                    {"resolutionSeconds":18,"retentionSeconds":480}]}}}
                """.formatted(enabled));
        result.getJsonObject("infrastructureHistory").getJsonObject("storage").put("directory", scratch.resolve("private-producer-history").toString());
        return result;
    }

    private static <T> T await(String label, Callable<T> condition) throws Exception {
        long end = System.nanoTime() + Duration.ofSeconds(50).toNanos();
        while (System.nanoTime() < end) {
            var found = condition.call();
            if (found != null) return found;
            Thread.sleep(250);
        }
        return fail("Timed out waiting for " + label);
    }
}
