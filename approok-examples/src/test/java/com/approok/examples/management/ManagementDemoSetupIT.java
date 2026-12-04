package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.Json;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

/** Verifies native setup and reuse of the administrator in a later demo run. */
class ManagementDemoSetupIT {

    @Test
    void keepsTheNativeAdministratorAcrossRuns(@TempDir Path scratch) throws Exception {
        int base = findPortRange();
        Path run = scratch.resolve("run");
        Path log = scratch.resolve("launcher.log");
        var launcher = startDemo(base, run, log);

        String userName = "first-admin";
        String password = UUID.randomUUID() + " :&";
        Path adminFile = run.resolve(DemoManagement.USER_FILE);
        Path codeFile = run.resolve(DemoManagement.SETUP_CODE_FILE);
        try {
            awaitReady(launcher, log);
            assertTrue(Files.notExists(adminFile));
            assertTrue(Files.notExists(run.resolve("management-access.json")));

            String origin = "https://127.0.0.1:" + (base + 5);
            String code = Files.readString(codeFile).strip();
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                    .sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem"))).build()) {
                assertEquals(403, submit(client, origin, "invalid-code", userName, password));
                assertTrue(Files.notExists(adminFile));
                assertEquals(303, submit(client, origin, code, userName, password));
                assertEquals(409, submit(client, origin, code, userName, password));
                verifyContinuousTraffic(client, origin, base, userName, password);
            }
            assertTrue(Files.isRegularFile(adminFile));
            assertTrue(Files.notExists(codeFile));
            assertFalse(Files.readString(adminFile).contains(password));
            try (var probe = new DemoProbe(base, run)) {
                probe.verifyManagement(ManagementDemoLauncher.ROLES, userName, password);
                verifyTraffic(probe, run, base, origin, userName, password, 300, 5);
            }
        } finally {
            stopDemo(launcher, run);
        }
        assertEquals(0, launcher.exitValue(), launcherLog(log));
        assertTrue(Files.isRegularFile(adminFile), "A user-selected administrator must survive demo shutdown");

        Path nextRun = scratch.resolve("next-run");
        Path nextLog = scratch.resolve("next-launcher.log");
        var restarted = startDemo(base, nextRun, nextLog, Map.of("APPROOK_DEMO_TELEMETRY_CONFIG", """
                {"schemaVersion":1,"liveTraffic":{"windowSeconds":120,"bucketSeconds":10}}
                """.strip()), adminFile.toString());
        try {
            awaitReady(restarted, nextLog);
            assertTrue(Files.notExists(nextRun.resolve(DemoManagement.SETUP_CODE_FILE)));
            assertEquals(-1L, Files.mismatch(adminFile, nextRun.resolve(DemoManagement.USER_FILE)));
            try (var probe = new DemoProbe(base, nextRun)) {
                probe.verifyManagement(ManagementDemoLauncher.ROLES, userName, password);
                verifyTraffic(probe, nextRun, base, "https://127.0.0.1:" + (base + 5), userName, password, 120, 10);
            }
        } finally {
            stopDemo(restarted, nextRun);
        }
        assertEquals(0, restarted.exitValue(), launcherLog(nextLog));
    }

    @Test
    void keepsOnlyTheNewestTelemetryRecordsWithinCapacity(@TempDir Path scratch) throws Exception {
        int capacity = 12;
        long retentionMs = Duration.ofMinutes(2).toMillis();
        withTelemetryDemo(scratch, retentionMs, capacity, (probe, api) -> {
            var initial = awaitDispatch(probe, api);
            String initialKey = telemetryKey(initial);
            for (int pulse = 0; pulse < 8; pulse++) {
                probe.pulse();
            }
            awaitTelemetry(() -> {
                var keys = api.keys();
                return keys.size() == capacity && !keys.asList().contains(initialKey);
            }, "Cache did not drop the oldest records when it reached capacity");
            assertTrue(System.currentTimeMillis() - initial.getLong("timestamp", 0) < retentionMs,
                    "The evicted record must still be within its time limit");

            var latest = api.latest(3);
            assertEquals(3, latest.size());
            long previous = Long.MAX_VALUE;
            for (var record : latest.streamAsJsonObject().toList()) {
                long timestamp = record.getLong("timestamp", 0);
                assertTrue(timestamp <= previous && timestamp >= initial.getLong("timestamp", 0),
                        "The limited response must contain newest records in descending timestamp order");
                previous = timestamp;
            }
            var retained = api.latest(capacity + 1);
            assertEquals(capacity, retained.size());
            var keys = new java.util.HashSet<String>();
            for (var record : retained.streamAsJsonObject().toList()) {
                assertFalse(record.getString("sourceNodeId", "").isBlank());
                assertTrue(record.getLong("seq", 0) > 0);
                assertTrue(keys.add(telemetryKey(record)), "Retained records must have distinct source/sequence keys");
            }
            assertFalse(keys.contains(initialKey), "The evicted record must not appear in the retained window");
            System.out.println("Verified telemetry capacity " + capacity + " and latest limit " + latest.size());
        });
    }

    @Test
    void expiresStoredTelemetryEvenBelowCapacity(@TempDir Path scratch) throws Exception {
        int capacity = 256;
        long retentionMs = Duration.ofSeconds(5).toMillis();
        withTelemetryDemo(scratch, retentionMs, capacity, (probe, api) -> {
            var initial = awaitDispatch(probe, api);
            String initialKey = telemetryKey(initial);
            assertTrue(api.keys().asList().contains(initialKey));
            long expiresAt = initial.getLong("timestamp", 0) + retentionMs;
            awaitTelemetry(() -> {
                var keys = api.keys();
                assertTrue(keys.size() < capacity, "Expiry must be independent of the record limit");
                return System.currentTimeMillis() > expiresAt && !keys.asList().contains(initialKey);
            }, "Expired telemetry remained in the cache");

            awaitTelemetry(() -> {
                long oldestAllowed = System.currentTimeMillis() - retentionMs;
                var latest = api.latest(capacity);
                assertTrue(latest.streamAsJsonObject().allMatch(record -> record.getLong("timestamp", 0) >= oldestAllowed));
                return hasDispatchTelemetry(latest);
            }, "Fresh HTTP and EventBus telemetry did not arrive after expiry");
            System.out.println("Verified physical telemetry expiry after " + retentionMs + " ms and delivery of fresh records");
        });
    }

    @Test
    void versionedConfigBoundsTelemetryByUtf8Bytes(@TempDir Path scratch) throws Exception {
        int capacity = 200;
        long maxBytes = 3072;
        long retentionMs = Duration.ofMinutes(2).toMillis();
        var shared = new JsonObject().put("schemaVersion", 1)
                .put("producer", new JsonObject().put("flushIntervalMs", 200).put("flushBatchSize", 16)
                        .put("maxBatchBytes", 8192).put("maxPendingBytes", 16384)
                        .put("collectorAddress", "demo-telemetry-v1")
                        .put("enabledTypes", new JsonArray(List.of("HTTP", "EVENTBUS"))))
                .put("events", new JsonObject().put("maxBytes", maxBytes).put("maxRecords", capacity)
                        .put("retentionMs", retentionMs));
        withTelemetryDemo(scratch, 1, 1, Map.of("APPROOK_DEMO_TELEMETRY_CONFIG", shared.encode()), (probe, api) -> {
            var initial = awaitDispatch(probe, api);
            String initialKey = telemetryKey(initial);
            for (int pulse = 0; pulse < 12; pulse++) {
                probe.pulse();
            }
            awaitTelemetry(() -> {
                var keys = api.keys();
                return keys.size() > 3 && keys.size() < capacity && !keys.asList().contains(initialKey);
            }, "The byte limit did not evict an older unexpired record below the count limit");
            var latest = api.latest(capacity);
            assertTrue(hasDispatchTelemetry(latest));
            assertTrue(latest.streamAsJsonObject().noneMatch(record -> "CLUSTER".equals(record.getString("type"))));
            assertTrue(System.currentTimeMillis() - initial.getLong("timestamp", 0) < retentionMs);
            long retainedBytes = latest.streamAsJsonObject()
                    .mapToLong(record -> Json.encode(record.toMap()).getBytes(StandardCharsets.UTF_8).length).sum();
            assertTrue(retainedBytes <= maxBytes && retainedBytes > maxBytes / 2);
            System.out.println("Verified telemetry UTF-8 byte cap " + maxBytes + " (observed " + retainedBytes
                    + "), v1 override precedence and custom ingest topic");
        });
    }

    private static JsonObject awaitDispatch(DemoProbe probe, TelemetryApi api) throws Exception {
        probe.pulse();
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        do {
            var latest = api.latest(12);
            if (hasDispatchTelemetry(latest)) {
                return latest.streamAsJsonObject().filter(ManagementDemoSetupIT::isHttpDispatch).findFirst().orElseThrow();
            }
            Thread.sleep(Duration.ofMillis(200));
        } while (System.nanoTime() < deadline);
        throw new AssertionError("HTTP and EventBus dispatch telemetry did not arrive");
    }

    private static boolean hasDispatchTelemetry(JsonArray records) {
        return records.streamAsJsonObject().anyMatch(ManagementDemoSetupIT::isHttpDispatch)
                && records.streamAsJsonObject().anyMatch(record -> DemoNode.EVENT_TOPIC.equals(record.getString("id"))
                        && "EVENTBUS".equals(record.getString("type")) && "eventbus".equals(record.getString("sourceNodeName"))
                        && Map.of("service", "orders", "event", "order-dispatched", "processedBy", "eventbus")
                                .equals(record.getValue("payload")));
    }

    private static boolean isHttpDispatch(JsonObject record) {
        return "orders.dispatch".equals(record.getString("id")) && "HTTP".equals(record.getString("type"))
                && "orders".equals(record.getString("sourceNodeName"))
                && Map.of("service", "orders", "statusCode", 200).equals(record.getValue("payload"));
    }

    private static String telemetryKey(JsonObject record) {
        return record.getString("sourceNodeId") + ":" + record.getLong("seq", 0);
    }

    private static void awaitTelemetry(Callable<Boolean> ready, String failure) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        do {
            if (ready.call()) {
                return;
            }
            Thread.sleep(Duration.ofMillis(200));
        } while (System.nanoTime() < deadline);
        throw new AssertionError(failure);
    }

    private static void withTelemetryDemo(Path scratch, long retentionMs, int capacity, TelemetryCheck check) throws Exception {
        withTelemetryDemo(scratch, retentionMs, capacity, Map.of(), check);
    }

    private static void withTelemetryDemo(Path scratch, long retentionMs, int capacity, Map<String, String> environment,
            TelemetryCheck check) throws Exception {
        int base = findPortRange();
        Path run = scratch.resolve("run");
        Path log = scratch.resolve("launcher.log");
        var overrides = new java.util.HashMap<>(environment);
        overrides.put("APPROOK_DEMO_TELEMETRY_RETENTION_MS", Long.toString(retentionMs));
        overrides.put("APPROOK_DEMO_TELEMETRY_MAX_RECORDS", Integer.toString(capacity));
        var launcher = startDemo(base, run, log, overrides);
        try {
            awaitReady(launcher, log);
            String origin = "https://127.0.0.1:" + (base + 5);
            String user = "telemetry-test-admin";
            String password = UUID.randomUUID().toString();
            String basic = "Basic " + Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
            try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                    .sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem"))).build();
                    var probe = new DemoProbe(base, run)) {
                String code = Files.readString(run.resolve(DemoManagement.SETUP_CODE_FILE)).strip();
                assertEquals(303, submit(client, origin, code, user, password));
                check.verify(probe, new TelemetryApi(client, origin, basic));
            }
        } finally {
            stopDemo(launcher, run);
        }
        assertEquals(0, launcher.exitValue(), launcherLog(log));
    }

    @FunctionalInterface
    private interface TelemetryCheck {
        void verify(DemoProbe probe, TelemetryApi api) throws Exception;
    }

    private record TelemetryApi(HttpClient client, String origin, String basic) {
        JsonArray latest(int limit) throws IOException, InterruptedException {
            return get("latest?limit=" + limit);
        }

        JsonArray keys() throws IOException, InterruptedException {
            return get("keys");
        }

        private JsonArray get(String path) throws IOException, InterruptedException {
            var request = HttpRequest.newBuilder(URI.create(origin + "/mgt/telemetry/" + path))
                    .timeout(Duration.ofSeconds(5)).header("Authorization", basic).GET().build();
            var response = client.send(request, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            return new JsonArray(response.body());
        }
    }

    private static void verifyContinuousTraffic(HttpClient client, String origin, int base, String userName, String password)
            throws Exception {
        String basic = "Basic " + Base64.getEncoder().encodeToString((userName + ":" + password)
                .getBytes(StandardCharsets.UTF_8));
        var before = syntheticCounters(client, origin, base, basic);
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        Map<String, Long> current;
        do {
            Thread.sleep(Duration.ofMillis(500));
            current = syntheticCounters(client, origin, base, basic);
            if (current.entrySet().stream().allMatch(counter -> counter.getValue() >= before.get(counter.getKey()) + 2)) {
                System.out.println("Verified recurring synthetic requests and replies: " + before + " -> " + current);
                return;
            }
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Synthetic traffic counters did not all grow across multiple rounds: " + before + " -> " + current);
    }

    private static Map<String, Long> syntheticCounters(HttpClient client, String origin, int base, String basic)
            throws Exception {
        var http = readTraffic(client, diagnosticsRequest(origin, "/mgt/http-servers/list", basic)).getJsonArray("servers");
        var tcp = readTraffic(client, diagnosticsRequest(origin, "/mgt/tcp-servers/list", basic)).getJsonArray("servers");
        var consumers = readTraffic(client, diagnosticsRequest(origin, "/mgt/consumers/list", basic)).getJsonArray("consumers");
        var counts = new LinkedHashMap<String, Long>();
        for (var role : List.of(DemoNode.Role.CATALOG, DemoNode.Role.PAYMENTS, DemoNode.Role.SHIPPING)) {
            String name = role.nodeName();
            var listener = http.streamAsJsonObject().filter(row -> name.equals(row.getString("nodeName")))
                    .findFirst().orElseThrow();
            assertEquals(role.httpPort(base), listener.getJsonObject("address").getInteger("port"));
            assertEquals(role == DemoNode.Role.PAYMENTS, listener.getBoolean("tls", false));
            counts.put(name + ".REST", listener.getLong("completedRequests"));
        }
        for (var role : List.of(DemoNode.Role.CATALOG, DemoNode.Role.SHIPPING)) {
            String name = role.nodeName();
            var listener = tcp.streamAsJsonObject().filter(row -> name.equals(row.getString("nodeName"))
                    && "application".equals(row.getString("kind"))).findFirst().orElseThrow();
            assertEquals(role.tcpPort(base), listener.getJsonObject("address").getInteger("port"));
            for (String metric : List.of("openedConnections", "closedConnections", "bytesRead", "bytesWritten")) {
                counts.put(name + "." + metric, listener.getLong(metric));
            }
        }
        var consumer = consumers.streamAsJsonObject().filter(row -> DemoNode.EVENT_TOPIC.equals(row.getString("topic")))
                .findFirst().orElseThrow();
        counts.put("eventbus.processedMessages", consumer.getJsonObject("metrics").getLong("processedMessages"));
        return counts;
    }

    private static HttpRequest diagnosticsRequest(String origin, String path, String basic) {
        return HttpRequest.newBuilder(URI.create(origin + path)).timeout(Duration.ofSeconds(5))
                .header("Authorization", basic).GET().build();
    }

    private static void verifyTraffic(DemoProbe probe, Path run, int base, String origin, String userName, String password,
            int window, int bucket) throws Exception {
        URI uri = URI.create(origin + "/mgt/traffic/snapshot");
        String basic = "Basic " + Base64.getEncoder().encodeToString((userName + ":" + password)
                .getBytes(StandardCharsets.UTF_8));
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem"))).build();
                var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            var anonymous = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).GET().build();
            assertEquals(401, client.send(anonymous, HttpResponse.BodyHandlers.discarding()).statusCode());

            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5))
                    .header("Authorization", basic).GET().build();
            var before = readTraffic(client, request);
            var nodes = before.getJsonArray("nodes");
            assertEquals(ManagementDemoLauncher.ROLES.size(), nodes.size());
            assertTrue(nodes.streamAsJsonObject().allMatch(node -> "observed".equals(node.getString("status"))));
            String gateway = trafficNodeId(nodes, "gateway");
            String orders = trafficNodeId(nodes, "orders");
            String inventory = trafficNodeId(nodes, "inventory");
            String eventBus = trafficNodeId(nodes, "eventbus");

            String fakePeer = "203.0.113.49";
            var missing = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + (base + 1) + "/api/orders/traffic-fixture-missing"))
                    .timeout(Duration.ofSeconds(5)).header("X-Forwarded-For", fakePeer)
                    .header("Forwarded", "for=" + fakePeer).GET().build();
            assertEquals(404, http.send(missing, HttpResponse.BodyHandlers.discarding()).statusCode());
            assertGatewayBodyTimeout(base + 1);
            for (int i = 0; i < 3; i++) probe.pulse();

            var after = readTraffic(client, request);
            assertEquals("current_members", after.getString("scope"));
            assertEquals(window, after.getLong("windowSeconds", -1));
            assertEquals(bucket, after.getLong("bucketSeconds", -1));
            assertTrue(after.getLong("capturedAt", 0) >= before.getLong("capturedAt", 0));
            assertFalse(after.getBoolean("partial", true));
            assertEquals(0, after.getJsonArray("unobservedNodes").size());
            String ordersRate = verifyGrowth(before, after, gateway, orders, "HTTP", "requests_per_minute", 3);
            String inventoryRate = verifyGrowth(before, after, gateway, inventory, "HTTP", "requests_per_minute", 3);
            String eventRate = verifyGrowth(before, after, orders, eventBus, "EVENTBUS", "messages_per_minute", 3);
            String tcpRate = verifyGrowth(before, after, orders, eventBus, "TCP", "bytes_per_minute", 1);

            var ingress = gatewayIngress(after, gateway);
            assertTrue(ingress.getLong("requests", 0) >= gatewayIngress(before, gateway).getLong("requests", 0) + 11);
            assertEquals(1, ingress.getLong("uniqueIps", 0));
            assertFalse(ingress.getBoolean("uniqueIpsLowerBound", true));
            assertEquals("not_configured", ingress.getString("countryData"));
            assertEquals(1, ingress.getJsonArray("groups").size());
            assertEquals("PRIVATE", ingress.getJsonArray("groups").getJsonObject(0).getString("countryCode"));
            assertFalse(after.encode().contains(fakePeer));
            assertFalse(after.encode().contains("127.0.0.1"));
            System.out.printf("Verified live traffic on isolated ports %d-%d (Management %d, window %d/%ds) HTTP Orders %s, "
                            + "HTTP Inventory %s, EventBus %s, TCP %s, ingress 404/504 and PRIVATE unique IPs 1%n",
                    base, base + DemoNode.LAST_PORT_OFFSET, base + 5, window, bucket, ordersRate, inventoryRate, eventRate, tcpRate);
        }
    }

    private static void assertGatewayBodyTimeout(int port) throws IOException {
        try (var socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(12000);
            // Send a decodable request head. The unfinished body exercises the real Gateway deadline.
            socket.getOutputStream().write(("GET /api/orders/status HTTP/1.1\r\nHost: localhost\r\n"
                    + "Content-Length: 1\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            var response = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
            String status = response.readLine();
            assertTrue(status != null && status.startsWith("HTTP/1.1 504"), () -> "Expected Gateway 504, got " + status);
        }
    }

    private static JsonObject readTraffic(HttpClient client, HttpRequest request) throws Exception {
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        assertEquals("no-store", response.headers().firstValue("Cache-Control").orElseThrow());
        return new JsonObject(response.body());
    }

    private static String trafficNodeId(JsonArray nodes, String name) {
        return nodes.streamAsJsonObject().filter(node -> name.equals(node.getString("name")))
                .findFirst().orElseThrow().getString("nodeId");
    }

    private static JsonObject gatewayIngress(JsonObject snapshot, String gateway) {
        return snapshot.getJsonArray("gatewayIngress").streamAsJsonObject()
                .filter(item -> gateway.equals(item.getString("nodeId"))).findFirst().orElseThrow();
    }

    private static String verifyGrowth(JsonObject before, JsonObject after, String from, String to,
            String protocol, String unit, long delta) {
        java.util.function.Predicate<JsonObject> edge = link -> protocol.equals(link.getString("protocol"))
                && from.equals(link.getString("fromNodeId")) && to.equals(link.getString("toNodeId"));
        long initial = before.getJsonArray("links").streamAsJsonObject().filter(edge).findFirst()
                .map(link -> link.getLong("total", 0)).orElse(0L);
        var current = after.getJsonArray("links").streamAsJsonObject().filter(edge).findFirst().orElseThrow();
        long total = current.getLong("total", 0);
        double rate = current.getDouble("ratePerMinute", 0);
        assertTrue(total >= initial + delta, current::encode);
        assertEquals(unit, current.getString("unit"));
        assertEquals("EVENTBUS".equals(protocol) ? to : from, current.getString("reportingNodeId"));
        assertEquals(total * 60.0 / current.getLong("windowSeconds", 0), rate, 0.000001);
        return "%d→%d (%s %s)".formatted(initial, total, rate, unit);
    }

    private static Process startDemo(int base, Path run, Path log, String... arguments) throws IOException {
        return startDemo(base, run, log, Map.of(), arguments);
    }

    static Process startDemo(int base, Path run, Path log, Map<String, String> overrides, String... arguments)
            throws IOException {
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        var launcher = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-cp", classpath, ManagementDemoLauncher.class.getName(), Integer.toString(base), run.toString());
        launcher.command().addAll(List.of(arguments));
        launcher.environment().putAll(overrides);
        return launcher.redirectErrorStream(true).redirectOutput(log.toFile()).start();
    }

    static void stopDemo(Process launcher, Path run) throws IOException, InterruptedException {
        if (Files.isDirectory(run)) {
            Files.writeString(run.resolve("stop"), "");
        }
        if (!launcher.waitFor(20, TimeUnit.SECONDS)) {
            launcher.descendants().forEach(ProcessHandle::destroyForcibly);
            launcher.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    static int submit(HttpClient client, String origin, String code, String userName, String password)
            throws IOException, InterruptedException {
        String form = "userName=" + encode(userName) + "&setupCode=" + encode(code)
                + "&password=" + encode(password) + "&confirmPassword=" + encode(password);
        var request = HttpRequest.newBuilder(URI.create(origin + "/mgt/ui/setup/"))
                .timeout(Duration.ofSeconds(5)).header("Origin", origin)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build();
        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    static void awaitReady(Process launcher, Path log) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (launcher.isAlive() && System.nanoTime() < deadline) {
            if (launcherLog(log).contains("APPROOK_DEMO_CLUSTER_READY")) {
                return;
            }
            Thread.sleep(Duration.ofMillis(200));
        }
        throw new AssertionError("The example launcher did not become ready\n" + launcherLog(log));
    }

    private static String launcherLog(Path log) throws IOException {
        // A running launcher may end the current snapshot halfway through a character.
        return new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
    }

    static int findPortRange() throws IOException {
        for (int attempt = 0; attempt < 20; attempt++) {
            int base = ThreadLocalRandom.current().nextInt(20000, 45000);
            var listeners = new ArrayList<ServerSocket>();
            try {
                for (int offset = 0; offset <= DemoNode.LAST_PORT_OFFSET; offset++) {
                    var socket = new ServerSocket();
                    listeners.add(socket);
                    socket.bind(new InetSocketAddress("127.0.0.1", base + offset));
                }
                return base;
            } catch (java.net.BindException portAlreadyInUse) {
                // Try a different contiguous range.
            } finally {
                for (var listener : listeners) {
                    listener.close();
                }
            }
        }
        throw new IOException("Could not find a loopback port range for the Management example");
    }
}
