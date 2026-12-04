package com.approok.examples.management;

import static com.approok.core.traffic.TrafficTrendCounters.bucketStart;
import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

class ManagementDemoTrendIT {
    private static final long SECOND = 1000;
    private static final long COARSE = 12_000;

    @Test void recoversLateTrafficAndReopensCompactedHistoryInASecondCluster(@TempDir Path scratch) throws Exception {
        Path disk = scratch.resolve("trends");
        var policy = new JsonObject("""
                {
                  "schemaVersion":1,
                  "producer":{"enabledTypes":[]},
                  "trends":{"enabled":true,"allowedLatenessSeconds":8,"pollIntervalMs":300,"tiers":[
                    {"resolutionSeconds":1,"retentionSeconds":7,"maxBytes":10485760},
                    {"resolutionSeconds":3,"retentionSeconds":20,"maxBytes":10485760},
                    {"resolutionSeconds":12,"retentionSeconds":120,"maxBytes":10485760}
                  ]}
                }
                """);
        policy.getJsonObject("trends").put("directory", disk.toString());
        var settings = Map.of("APPROOK_DEMO_TELEMETRY_CONFIG", policy.encode());
        int firstPort = ManagementDemoSetupIT.findPortRange();
        Saved saved = run(scratch.resolve("first"), firstPort, settings, (api, probe) -> {
            var names = api.members();
            String gateway = names.get("gateway");
            String orders = names.get("orders");
            String eventbus = names.get("eventbus");
            assertNotNull(gateway);
            assertNotNull(orders);
            assertNotNull(eventbus);
            assertEquals(401, api.get("traffic/history-capabilities", false).statusCode());
            var capabilities = new JsonObject(api.get("traffic/history-capabilities", true).body());
            assertEquals(java.util.List.of(1, 3, 12), capabilities.getJsonObject("trends").getJsonArray("tiers")
                    .streamAsJsonObject().map(tier -> tier.getInteger("resolutionSeconds")).toList());
            assertTrue(capabilities.getJsonObject("trends").getInteger("maxQueryPoints") > 0);
            assertNull(capabilities.getJsonObject("uniqueIp"));
            assertFalse(capabilities.encode().contains(disk.toString()));
            assertEquals(401, api.get("traffic/trends?fromMs=0&toMs=1000&resolutionSeconds=1", false).statusCode());
            assertEquals(400, api.get("traffic/trends?fromMs=1&toMs=1000&resolutionSeconds=1", true).statusCode());
            assertEquals(400, api.get("traffic/trends?fromMs=0&toMs=1000&resolutionSeconds=1&metric=invalid", true).statusCode());
            assertEquals(0, new JsonArray(api.get("telemetry/latest", true).body()).size());

            long expectedCoarse = await("a committed baseline near the start of a coarse interval", () -> {
                long now = System.currentTimeMillis();
                long start = bucketStart(now, COARSE);
                if (now - start > 4500) return null;
                return total(api.point(start, 12, gateway), "GATEWAY_REQUESTS", null, null, "PRIVATE") > 0 ? start : null;
            });

            Path blocker = await("available staging path", () -> {
                try { return Files.createDirectory(disk.resolve("pending.tmp")); }
                catch (FileAlreadyExistsException busy) { return null; }
            });
            long lateSlot;
            long before;
            try {
                before = total(api.point(expectedCoarse, 12, gateway), "GATEWAY_REQUESTS", null, null, "PRIVATE");
                Thread.sleep(Duration.ofMillis(1050));
                lateSlot = nextSampleSlot();
                probe.pulse();
                assertEquals(expectedCoarse, bucketStart(lateSlot, COARSE));
                await("Management reporting the failed disk write", () -> {
                    var response = api.query(lateSlot, 1, gateway);
                    return "disk_error".equals(response.getJsonObject("collection").getString("state"))
                            && System.currentTimeMillis() >= lateSlot + SECOND ? response : null;
                });
                assertEquals("missing", api.point(lateSlot, 1, gateway).getString("status"));
                assertEquals(before, total(api.point(expectedCoarse, 12, gateway), "GATEWAY_REQUESTS", null, null, "PRIVATE"));
            } finally { Files.delete(blocker); }

            var repaired = await("the delayed fine bucket and corrected parent", () -> {
                var point = api.point(lateSlot, 1, gateway);
                if (total(point, "GATEWAY_REQUESTS", null, null, "PRIVATE") == 0) return null;
                return api.point(expectedCoarse, 12, gateway);
            });
            long repairedTotal = total(repaired, "GATEWAY_REQUESTS", null, null, "PRIVATE");
            assertTrue(repairedTotal > before);
            var allTraffic = api.point(expectedCoarse, 12, null);
            assertTrue(total(allTraffic, "HTTP", gateway, orders, null) > 0);
            assertTrue(total(allTraffic, "EVENTBUS", orders, eventbus, null) > 0);
            assertTrue(total(allTraffic, "TCP", orders, eventbus, null) > 0);
            var finalized = await("the finalized coarse report with fine rows aged out", () -> {
                var point = api.point(expectedCoarse, 12, gateway);
                return point.getBoolean("finalized", false) && "missing".equals(api.point(lateSlot, 1, gateway).getString("status"))
                        ? point : null;
            });
            long committed = total(finalized, "GATEWAY_REQUESTS", null, null, "PRIVATE");
            assertTrue(committed >= repairedTotal);
            assertTrue(total(api.point(bucketStart(lateSlot, 3000), 3, gateway), "GATEWAY_REQUESTS", null, null, "PRIVATE") > 0);
            assertFalse(finalized.encode().contains("127.0.0.1"));
            assertFalse(finalized.encode().contains("uniqueIps"));
            System.out.printf("Trend first boot ports %d-%d: delayed fine bucket %d, parent PRIVATE %d→%d, compacted final %d%n",
                    firstPort, firstPort + DemoNode.LAST_PORT_OFFSET, lateSlot, before, repairedTotal, committed);
            return new Saved(gateway, expectedCoarse, committed);
        });

        int restartPort = ManagementDemoSetupIT.findPortRange();
        while (restartPort == firstPort) restartPort = ManagementDemoSetupIT.findPortRange();
        int secondPort = restartPort;
        run(scratch.resolve("restarted"), secondPort, settings, (api, probe) -> {
            var loaded = api.point(saved.start(), 12, saved.gateway());
            assertTrue(loaded.getBoolean("finalized", false));
            assertEquals(saved.total(), total(loaded, "GATEWAY_REQUESTS", null, null, "PRIVATE"));
            String newGateway = api.members().get("gateway");
            assertNotEquals(saved.gateway(), newGateway);
            long newSlot = nextSampleSlot();
            probe.pulse();
            var fresh = await("new source data alongside recovered history", () -> {
                var point = api.point(newSlot, 1, newGateway);
                return total(point, "GATEWAY_REQUESTS", null, null, "PRIVATE") > 0 ? point : null;
            });
            System.out.printf("Trend restart ports %d-%d: old hour-equivalent %d requests, new fine bucket %d requests%n",
                    secondPort, secondPort + DemoNode.LAST_PORT_OFFSET, saved.total(),
                    total(fresh, "GATEWAY_REQUESTS", null, null, "PRIVATE"));
            return saved;
        });
    }

    private static Saved run(Path parent, int base, Map<String, String> settings, Check check) throws Exception {
        Files.createDirectory(parent);
        Path run = parent.resolve("run");
        Path log = parent.resolve("launcher.log");
        var process = ManagementDemoSetupIT.startDemo(base, run, log, settings);
        String origin = "https://127.0.0.1:" + (base + 5);
        String user = "trend-test-admin";
        String password = UUID.randomUUID().toString();
        String basic = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        Saved result;
        try {
            ManagementDemoSetupIT.awaitReady(process, log);
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                    .sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem"))).build();
                    var probe = new DemoProbe(base, run)) {
                String setup = Files.readString(run.resolve(DemoManagement.SETUP_CODE_FILE)).strip();
                assertEquals(303, ManagementDemoSetupIT.submit(client, origin, setup, user, password));
                result = check.verify(new Api(client, origin, basic), probe);
            }
        } finally { ManagementDemoSetupIT.stopDemo(process, run); }
        assertEquals(0, process.exitValue());
        return result;
    }

    private static <T> T await(String description, Callable<T> check) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        do {
            T value = check.call();
            if (value != null) return value;
            Thread.sleep(Duration.ofMillis(150));
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static long nextSampleSlot() throws Exception {
        return await("the start of a fine bucket", () -> {
            long now = System.currentTimeMillis();
            return now % SECOND < 250 ? bucketStart(now, SECOND) : null;
        });
    }

    private static long total(JsonObject point, String metric, String from, String to, String country) {
        return point.getJsonArray("sources").streamAsJsonObject()
                .flatMap(row -> row.getJsonArray("counts").streamAsJsonObject())
                .filter(count -> {
                    var series = count.getJsonObject("series");
                    return metric.equals(series.getString("metric")) && java.util.Objects.equals(from, series.getString("fromNodeId"))
                            && java.util.Objects.equals(to, series.getString("toNodeId"))
                            && java.util.Objects.equals(country, series.getString("countryCode"));
                }).mapToLong(count -> count.getLong("total", 0)).sum();
    }

    @FunctionalInterface private interface Check { Saved verify(Api api, DemoProbe probe) throws Exception; }
    private record Saved(String gateway, long start, long total) {}

    private record Api(HttpClient client, String origin, String basic) {
        HttpResponse<String> get(String path, boolean authorized) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(origin + "/mgt/" + path)).timeout(Duration.ofSeconds(5));
            if (authorized) request.header("Authorization", basic);
            return client.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
        }

        Map<String, String> members() throws Exception {
            var response = get("nodes/list", true);
            assertEquals(200, response.statusCode());
            var nodes = new JsonObject(response.body()).getJsonArray("nodes");
            assertEquals(ManagementDemoLauncher.ROLES.size(), nodes.size());
            return nodes.streamAsJsonObject().collect(java.util.stream.Collectors.toMap(
                    node -> node.getString("name"), node -> node.getString("nodeId")));
        }

        JsonObject query(long start, int resolution, String source) throws Exception {
            var response = get("traffic/trends?fromMs=" + start + "&toMs=" + (start + resolution * SECOND)
                    + "&resolutionSeconds=" + resolution + (source == null ? "" : "&sourceNodeId=" + source), true);
            assertEquals(200, response.statusCode(), response::body);
            assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
            return new JsonObject(response.body());
        }

        JsonObject point(long start, int resolution, String source) throws Exception {
            return query(start, resolution, source).getJsonObject("history").getJsonArray("buckets").getJsonObject(0);
        }
    }
}
