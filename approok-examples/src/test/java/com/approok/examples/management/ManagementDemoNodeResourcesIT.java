package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonObject;

class ManagementDemoNodeResourcesIT {

    private static final int FAST_ENVIRONMENT_INTERVAL_MS = 1_250;

    @Test
    void reportsBothResourceGroupsFromAllNodes(@TempDir Path scratch) throws Exception {
        verifyResources(scratch, true, true);
    }

    @Test
    void reportsJvmWithEnvironmentDisabled(@TempDir Path scratch) throws Exception {
        verifyResources(scratch, true, false);
    }

    @Test
    void reportsEnvironmentWithJvmDisabled(@TempDir Path scratch) throws Exception {
        verifyResources(scratch, false, true);
    }

    private static void verifyResources(Path scratch, boolean jvmEnabled, boolean environmentEnabled) throws Exception {
        int base = ManagementDemoSetupIT.findPortRange();
        Path run = scratch.resolve("run");
        Path log = scratch.resolve("launcher.log");
        var settings = new JsonObject().put("jvmEnabled", jvmEnabled).put("environmentEnabled", environmentEnabled);
        if (!jvmEnabled) {
            settings.put("sampleIntervalMs", FAST_ENVIRONMENT_INTERVAL_MS);
        }
        var config = new JsonObject().put("schemaVersion", 1).put("nodeResources", settings);
        var launcher = ManagementDemoSetupIT.startDemo(base, run, log,
                Map.of("APPROOK_DEMO_TELEMETRY_CONFIG", config.encode()));
        try {
            ManagementDemoSetupIT.awaitReady(launcher, log);
            String origin = "https://127.0.0.1:" + (base + 5);
            String userName = "node-resources-admin";
            String password = UUID.randomUUID().toString();
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                    .sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem"))).build()) {
                String setupCode = Files.readString(run.resolve(DemoManagement.SETUP_CODE_FILE)).strip();
                assertEquals(303, ManagementDemoSetupIT.submit(client, origin, setupCode, userName, password));
                String auth = "Basic " + Base64.getEncoder()
                        .encodeToString((userName + ":" + password).getBytes(StandardCharsets.UTF_8));
                var names = new HashMap<String, String>();
                get(client, origin, "list", auth).getJsonArray("nodes").streamAsJsonObject()
                        .forEach(node -> names.put(node.getString("nodeId"), node.getString("name")));
                // The demo JVMs can take several seconds to initialize the platform CPU readers.
                long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
                var nodes = healthyNodes(client, origin, auth);
                while (nodes.stream().anyMatch(node -> !hasReadings(node, jvmEnabled, environmentEnabled))
                        && System.nanoTime() < deadline) {
                    Thread.sleep(Duration.ofMillis(250));
                    nodes = healthyNodes(client, origin, auth);
                }
                assertEquals(names.keySet(), nodes.stream().map(node -> node.getString("nodeId")).collect(Collectors.toSet()));
                for (var node : nodes) {
                    assertEquals("healthy", node.getString("status"));
                    var runtime = node.getJsonObject("runtime");
                    var resources = resources(node);
                    String name = names.get(node.getString("nodeId"));
                    assertNotNull(resources, "A resource snapshot should have been sampled in the background on " + name);
                    long measuredAt = resources.getLong("measuredAt", 0);
                    assertTrue(measuredAt > 0 && measuredAt <= runtime.getLong("observedAt", 0));
                    var jvm = resources.getJsonObject("jvm");
                    assertEquals(jvmEnabled, resources.containsKey("jvm"));
                    if (jvmEnabled) {
                        assertCpuPercent(jvm);
                        long used = jvm.getLong("heapUsedBytes", -1);
                        long committed = jvm.getLong("heapCommittedBytes", -1);
                        assertTrue(used >= 0 && committed >= used && jvm.getLong("heapMaxBytes", -1) >= committed);
                    }
                    var environment = resources.getJsonObject("environment");
                    assertEquals(environmentEnabled, resources.containsKey("environment"));
                    if (environmentEnabled) {
                        assertCpuPercent(environment);
                        long used = environment.getLong("ramUsedBytes", -1);
                        long total = environment.getLong("ramTotalBytes", 0);
                        assertTrue(used >= 0 && total > 0 && used <= total);
                    }
                    if (jvmEnabled && environmentEnabled && ("orders".equals(name) || "inventory".equals(name))) {
                        System.out.printf("Verified %s resource sample %s%n", name, resources.encode());
                    }
                }
                if (environmentEnabled && !jvmEnabled) {
                    long earliestNewSample = nodes.stream().mapToLong(node -> resources(node).getLong("measuredAt")).max().orElseThrow();
                    long refreshDeadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
                    do {
                        Thread.sleep(Duration.ofMillis(200));
                        nodes = healthyNodes(client, origin, auth);
                    } while (!refreshed(nodes, earliestNewSample) && System.nanoTime() < refreshDeadline);
                    assertTrue(refreshed(nodes, earliestNewSample), "Expected all nodes to sample again at the configured cadence");
                }
                System.out.printf("Verified %d healthy nodes via port %d (JVM=%b, environment=%b)%n",
                        nodes.size(), base + 5, jvmEnabled, environmentEnabled);
            }
        } finally {
            ManagementDemoSetupIT.stopDemo(launcher, run);
        }
        assertEquals(0, launcher.exitValue());
    }

    private static JsonObject get(HttpClient client, String origin, String route, String authorization) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(origin + "/mgt/nodes/" + route))
                .header("Authorization", authorization).timeout(Duration.ofSeconds(10)).GET().build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        return new JsonObject(response.body());
    }

    private static void assertCpuPercent(JsonObject group) {
        double cpu = group.getDouble("cpuPercent", -1d);
        assertTrue(cpu >= 0 && cpu <= 100);
    }

    private static List<JsonObject> healthyNodes(HttpClient client, String origin, String auth) throws Exception {
        var health = get(client, origin, "health", auth);
        assertFalse(health.getBoolean("partial", true));
        var nodes = health.getJsonArray("nodes");
        assertEquals(ManagementDemoLauncher.ROLES.size(), nodes.size());
        return nodes.streamAsJsonObject().toList();
    }

    private static JsonObject resources(JsonObject node) {
        return node.getJsonObject("runtime").getJsonObject("resources");
    }

    private static boolean hasReadings(JsonObject node, boolean jvm, boolean environment) {
        var sample = resources(node);
        return sample != null
                && (!jvm || hasCpuReading(sample.getJsonObject("jvm")))
                && (!environment || hasCpuReading(sample.getJsonObject("environment")));
    }

    private static boolean hasCpuReading(JsonObject group) {
        return group != null && group.getDouble("cpuPercent") != null;
    }

    private static boolean refreshed(List<JsonObject> nodes, long previous) {
        return nodes.stream().allMatch(node -> resources(node).getLong("measuredAt") > previous);
    }
}
