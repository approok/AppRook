package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;

class ManagementDemoTelemetryHealthIT {
    private static final String ADMIN = "telemetry-health-admin";
    private static final Duration TIMEOUT = Duration.ofSeconds(6);

    @Test void preservesHistoryAndDetectsARestartedProducer(@TempDir Path scratch) throws Exception {
        Path calendar = scratch.resolve("calendar.txt");
        Files.writeString(calendar, "2026-03-01T12:00:00Z");
        var config = profile(scratch, 8 * 1024 * 1024, true);
        var gatewayConfig = new JsonObject(config.encode());
        gatewayConfig.put("gatewayUniqueIp", gatewayConfig.getJsonObject("gatewayUniqueIp").put("dailyRetention", 1));
        try (var cluster = new Cluster(scratch, Map.of("APPROOK_DEMO_CALENDAR_CLOCK_FILE", calendar.toString()),
                config, Map.of("gateway", gatewayConfig))) {
            Path run = cluster.firstRun;
            long oldSlot;
            long oldCount;
            try (var api = cluster.setup(run); var probe = new DemoProbe(cluster.base, run)) {
                assertEquals(401, api.fetch("telemetry/health", false).statusCode());
                probe.pulse();
                oldSlot = await("prior closed traffic", () -> positiveBucket(api, 0));
                oldCount = traffic(api.trends(oldSlot, oldSlot + 1000));
                await("successful history collection", () -> {
                    var health = api.health();
                    return health.getJsonObject("trends").getLong("lastSuccessfulAt") != null && health.getJsonObject("gatewayIp").getLong("lastSuccessfulAt") != null
                            && api.ip("2026-03-01").getLong("estimate", -1) == 1 ? health : null;
                });
                changeCalendar(calendar, "2026-03-02T12:00:00Z");
                probe.pulse();
                await("a new calendar day's source report", () -> api.ip("2026-03-02").getLong("estimate", -1) == 1 ? true : null);
            }
            Path restarted = cluster.restartManagement(config);
            try (var api = cluster.open(restarted); var probe = new DemoProbe(cluster.base, restarted)) {
                assertEquals(oldCount, traffic(api.trends(oldSlot, oldSlot + 1000)));
                assertEquals(1, api.ip("2026-03-01").getLong("estimate", -1));
                assertTrue(field(api.health(), "trends", "storage").getLong("usedBytes") > 0);
                long after = floorSecond(System.currentTimeMillis());
                await("new traffic and IP collection after Management restart", () -> {
                    probe.pulse();
                    var health = api.health();
                    return positiveBucket(api, after) != null && health.getJsonObject("gatewayIp").getLong("lastSuccessfulAt") != null
                            && api.ip("2026-03-02").getLong("estimate", -1) == 1 ? true : null;
                });
                var priorNode = await("observed Orders producer", () -> node(api.health(), "orders", "ok"));
                String oldId = priorNode.getString("nodeId");
                cluster.stop("orders");
                var stale = await("departed Orders sample", () -> node(api.health(), "orders", "stale"));
                assertEquals(oldId, stale.getString("nodeId"));
                assertNull(stale.getJsonObject("configuration"));
                assertTrue(stale.getLong("lastSeenAt") > 0);
                cluster.start("orders", restarted, config);
                var recovered = await("new Orders producer observation", () -> node(api.health(), "orders", "ok"));
                assertNotEquals(oldId, recovered.getString("nodeId"));
                long priorWrites = api.health().getJsonObject("collector").getLong("storedRecords");
                probe.pulse();
                await("fresh event write after producer restart", () -> api.health().getJsonObject("collector").getLong("storedRecords") > priorWrites
                        ? true : null);
                System.out.printf("Telemetry health restart Management=%d: old trend=%d, saved daily IP=1, fresh trend/IP, Orders stale→reporting%n",
                        cluster.base + 5, oldCount);
            }
        }
    }

    @Test void observesRealQueuePressureThenRecovery(@TempDir Path scratch) throws Exception {
        var shared = new JsonObject().put("schemaVersion", 1).put("health", healthPolicy())
                .put("events", new JsonObject().put("maxRecords", 53));
        var slow = new JsonObject(shared.encode()).put("producer", new JsonObject().put("flushIntervalMs", 16000)
                .put("maxPoolSize", 2).put("flushBatchSize", 2).put("maxPendingBytes", 2048)
                .put("enabledTypes", new JsonArray(List.of("HTTP"))));
        try (var cluster = new Cluster(scratch, Map.of("APPROOK_DEMO_TELEMETRY_MAX_RECORDS", "17",
                "APPROOK_DEMO_TELEMETRY_RETENTION_MS", "72000"), shared, Map.of("orders", slow));
                var api = cluster.setup(cluster.firstRun); var http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()) {
            for (int i = 0; i < 15; i++) {
                var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + (cluster.base + 3) + "/orders/status")).timeout(TIMEOUT).GET().build();
                assertEquals(200, http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode());
            }
            var full = await("real queue saturation", () -> {
                var node = node(api.health(), "orders", "ok");
                var pool = node == null ? null : node.getJsonObject("producer");
                return pool != null && pool.getInteger("pendingRecords") == 2 && pool.getJsonObject("drops").getLong("queueRecords") > 0 ? node : null;
            });
            var policy = field(full, "configuration", "producer");
            assertEquals(2, policy.getInteger("maxPendingRecords"));
            assertEquals(2048, policy.getLong("maxPendingBytes"));
            var effective = field(api.health(), "configuration", "events");
            assertEquals(53, effective.getInteger("maxRecords"));
            assertEquals(72000, effective.getLong("retentionMs"));
            long dropped = field(full, "producer", "drops").getLong("queueRecords");
            var drained = await("scheduled flush to the real collector", () -> {
                var sample = node(api.health(), "orders", "ok");
                var pool = sample == null ? null : sample.getJsonObject("producer");
                return pool != null && pool.getInteger("pendingRecords") == 0 && pool.getLong("submittedRecords") == 2 ? pool : null;
            });
            assertEquals(dropped, drained.getJsonObject("drops").getLong("queueRecords"));
            await("stored Orders events", () -> new JsonArray(api.fetch("telemetry/latest", true).body()).streamAsJsonObject()
                    .anyMatch(row -> "orders.status".equals(row.getString("id"))) ? true : null);
            var health = api.health();
            assertNull(health.getJsonObject("trends"));
            assertNull(health.getJsonObject("gatewayIp"));
            System.out.printf("Telemetry health queue Management=%d: 2/2 pending, %d queue-limit drops, 0 pending after flush, 2 submitted%n",
                    cluster.base + 5, dropped);
        }
    }

    @Test void reportsRealIpBudgetRejectionAndAcceptsNewWritesAfterRecovery(@TempDir Path scratch) throws Exception {
        Path calendar = Files.writeString(scratch.resolve("calendar.txt"), "2026-03-01T12:00:00Z");
        var tight = profile(scratch, 8 * 1024 * 1024, true);
        tight.put("gatewayUniqueIp", tight.getJsonObject("gatewayUniqueIp").put("maxDiskBytes", 65536));
        String rejectedDay = null;
        try (var cluster = new Cluster(scratch, Map.of("APPROOK_DEMO_CALENDAR_CLOCK_FILE", calendar.toString()), tight, Map.of())) {
            try (var api = cluster.setup(cluster.firstRun); var probe = new DemoProbe(cluster.base, cluster.firstRun)) {
                probe.pulse();
                await("baseline IP data on the small disk", () -> api.ip("2026-03-01").getLong("estimate", -1) == 1 ? true : null);
                JsonObject limited = null;
                for (int day = 2; day <= 8; day++) {
                    String period = "2026-03-0" + day;
                    changeCalendar(calendar, period + "T12:00:00Z");
                    probe.pulse();
                    var health = await("checkpoint for " + period, () -> {
                        var ip = api.health().getJsonObject("gatewayIp");
                        return "budget_rejected".equals(ip.getString("state")) || api.ip(period).getLong("estimate", -1) == 1 ? ip : null;
                    });
                    if ("budget_rejected".equals(health.getString("state"))) {
                        limited = health;
                        rejectedDay = period;
                        break;
                    }
                }
                assertNotNull(limited, "Real Gateway reports must reach the checkpoint limit");
                assertEquals(1, limited.getLong("budgetEpisodes"));
                assertEquals(1, limited.getLong("observedGateways"));
                var storage = limited.getJsonObject("storage");
                assertEquals(65536, storage.getLong("limitBytes"));
                assertTrue(storage.getLong("usedBytes") <= storage.getLong("limitBytes"));
                Thread.sleep(Duration.ofMillis(1250));
                assertEquals(1, api.health().getJsonObject("gatewayIp").getLong("budgetEpisodes"));
                assertEquals(1, api.ip("2026-03-01").getLong("estimate", -1));
                assertEquals("budget_rejected", api.ip(rejectedDay).getString("collectionStatus"));
                System.out.printf("Telemetry health budget Management=%d: %d/%d B committed, 1 rejection episode across retries, old estimate=1%n",
                        cluster.base + 5, storage.getLong("usedBytes"), storage.getLong("limitBytes"));
            }
            var wider = new JsonObject(tight.encode());
            wider.put("gatewayUniqueIp", wider.getJsonObject("gatewayUniqueIp").put("maxDiskBytes", 4 * 1024 * 1024));
            Path restarted = cluster.restartManagement(wider);
            String period = rejectedDay;
            try (var api = cluster.open(restarted); var probe = new DemoProbe(cluster.base, restarted)) {
                assertEquals(1, api.ip("2026-03-01").getLong("estimate", -1));
                probe.pulse();
                await("new checkpoint after the budget increase", () -> api.ip(period).getLong("estimate", -1) == 1 ? true : null);
                assertNotNull(api.health().getJsonObject("gatewayIp").getLong("lastSuccessfulAt"));
                System.out.printf("Telemetry health budget recovery Management=%d: prior and newly committed day estimates=1%n", cluster.base + 5);
            }
        }
    }

    private static JsonObject field(JsonObject owner, String first, String second) {
        return owner.getJsonObject(first).getJsonObject(second);
    }

    private static JsonObject node(JsonObject health, String name, String state) {
        return health.getJsonArray("nodes").streamAsJsonObject().filter(node -> name.equals(node.getString("name"))
                && state.equals(node.getString("state"))).findFirst().orElse(null);
    }

    private static long floorSecond(long time) { return time - time % 1000; }

    private static Long positiveBucket(Api api, long earliest) throws Exception {
        long end = floorSecond(System.currentTimeMillis());
        long start = Math.max(earliest, end - 12000);
        if (end <= start) return null;
        return api.trends(start, end).getJsonArray("buckets").streamAsJsonObject().filter(bucket -> trafficPoint(bucket) > 0)
                .map(bucket -> bucket.getLong("startMs")).findFirst().orElse(null);
    }

    private static long traffic(JsonObject history) { return history.getJsonArray("buckets").streamAsJsonObject().mapToLong(ManagementDemoTelemetryHealthIT::trafficPoint).sum(); }

    private static long trafficPoint(JsonObject bucket) {
        return bucket.getJsonArray("sources").streamAsJsonObject().flatMap(source -> source.getJsonArray("counts").streamAsJsonObject())
                .mapToLong(item -> item.getLong("total")).sum();
    }

    private static <T> T await(String label, Callable<T> condition) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(25).toNanos();
        do {
            var value = condition.call();
            if (value != null) return value;
            Thread.sleep(Duration.ofMillis(200));
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for " + label);
    }

    private static JsonObject healthPolicy() { return new JsonObject().put("pollIntervalMs", 500).put("staleAfterMs", 3000).put("maxNodes", 16); }

    private static JsonObject profile(Path scratch, int diskLimit, boolean withIp) throws Exception {
        var tiers = new JsonArray();
        for (int width : new int[] {1, 3, 12}) tiers.add(new JsonObject().put("resolutionSeconds", width).put("retentionSeconds", 300)
                .put("maxBytes", 2 * 1024 * 1024));
        var result = new JsonObject().put("schemaVersion", 1).put("health", healthPolicy()).put("trends", new JsonObject()
                .put("enabled", true).put("directory", scratch.resolve("private-trend-store").toString()).put("maxDiskBytes", diskLimit)
                .put("allowedLatenessSeconds", 16).put("pollIntervalMs", 350).put("tiers", tiers));
        if (withIp) {
            byte[] key = new byte[32];
            new java.security.SecureRandom().nextBytes(key);
            Path file = scratch.resolve("private-hll-key");
            DemoManagement.writePrivate(file, key);
            result.put("gatewayUniqueIp", new JsonObject().put("dailyEnabled", true).put("monthlyEnabled", true)
                    .put("keyFile", file.toString()).put("directory", scratch.resolve("private-ip-store").toString()).put("pollIntervalMs", 500));
        }
        return result;
    }

    private static void changeCalendar(Path clock, String value) throws Exception {
        Path next = Files.writeString(clock.resolveSibling("calendar.next"), value);
        await("atomic test clock update", () -> {
            try { Files.move(next, clock, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); return true; }
            catch (FileSystemException occupied) { return null; }
        });
    }

    static final class Cluster implements AutoCloseable {
        final int base = ManagementDemoSetupIT.findPortRange();
        final Path scratch;
        final Path firstRun;
        final Map<String, String> environment;
        final List<String> nodeRoles;
        final Map<String, Process> processes = new HashMap<>();
        final String password = UUID.randomUUID().toString();

        Cluster(Path scratch, Map<String, String> environment, JsonObject shared, Map<String, JsonObject> roles) throws Exception {
            this(scratch, environment, shared, roles, ManagementDemoLauncher.ROLES);
        }

        Cluster(Path scratch, Map<String, String> environment, JsonObject shared, Map<String, JsonObject> roles, List<String> nodeRoles) throws Exception {
            this.scratch = scratch;
            this.firstRun = Files.createDirectory(scratch.resolve("first"));
            this.environment = environment;
            this.nodeRoles = List.copyOf(nodeRoles);
            try {
                for (String role : this.nodeRoles) start(role, firstRun, roles.getOrDefault(role, shared));
            } catch (Exception | AssertionError failure) {
                try { close(); } catch (Exception cleanup) { failure.addSuppressed(cleanup); }
                throw failure;
            }
        }

        void start(String role, Path directory, JsonObject settings) throws Exception {
            String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            Path log = Files.createTempFile(scratch, role + "-", ".log");
            var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", executable).toString(),
                    "-Dfile.encoding=UTF-8", "-cp", cp, DemoNode.class.getName(), role, Integer.toString(base), directory.toString());
            builder.directory(directory.toFile()).redirectErrorStream(true).redirectOutput(log.toFile());
            builder.environment().putAll(environment);
            builder.environment().put(DemoTelemetryProfile.ENV, settings.encode());
            var process = builder.start();
            processes.put(role, process);
            await("demo role " + role, () -> {
                assertTrue(process.isAlive(), "Demo role exited early. Log file " + log.getFileName());
                return new String(Files.readAllBytes(log), StandardCharsets.UTF_8).contains("APPROOK_DEMO_READY " + role) ? true : null;
            });
        }

        void stop(String role) throws Exception {
            var process = processes.remove(role);
            if (process == null) return;
            process.getOutputStream().close();
            if (!process.waitFor(12, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            assertEquals(0, process.exitValue(), "Isolated role shutdown " + role);
        }

        Path restartManagement(JsonObject settings) throws Exception {
            stop("management");
            Path run = Files.createDirectory(scratch.resolve("restarted"));
            DemoManagement.writePrivate(run.resolve(DemoManagement.USER_FILE), Files.readString(firstRun.resolve(DemoManagement.USER_FILE)));
            start("management", run, settings);
            return run;
        }

        Api setup(Path run) throws Exception {
            var api = open(run);
            String code = Files.readString(run.resolve(DemoManagement.SETUP_CODE_FILE)).strip();
            assertEquals(303, ManagementDemoSetupIT.submit(api.http, api.origin, code, ADMIN, password));
            return api;
        }

        Api open(Path run) throws Exception { return new Api(base, run, password); }

        @Override public void close() throws Exception {
            var failures = new ArrayList<Throwable>();
            for (String role : nodeRoles.reversed()) {
                try { stop(role); } catch (Exception | AssertionError failure) { failures.add(failure); }
            }
            if (!failures.isEmpty()) {
                var failure = new IllegalStateException("Isolated roles did not close cleanly");
                failures.forEach(failure::addSuppressed);
                throw failure;
            }
        }
    }

    static final class Api implements AutoCloseable {
        final HttpClient http;
        final String origin;
        private final String basic;

        Api(int base, Path run, String password) throws Exception {
            origin = "https://127.0.0.1:" + (base + 5);
            http = HttpClient.newBuilder().connectTimeout(TIMEOUT).sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem"))).build();
            basic = "Basic " + Base64.getEncoder().encodeToString((ADMIN + ":" + password).getBytes(StandardCharsets.UTF_8));
        }

        HttpResponse<String> fetch(String path, boolean authenticated) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(origin + "/mgt/" + path)).timeout(TIMEOUT).GET();
            if (authenticated) request.header("Authorization", basic);
            return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        JsonObject health() throws Exception {
            var reply = fetch("telemetry/health", true);
            assertEquals(200, reply.statusCode());
            assertFalse(reply.body().matches("(?s).*(private-trend-store|private-ip-store|private-hll-key|keyFile|collectorAddress|epochTag|registers|password).*"));
            return new JsonObject(reply.body());
        }

        JsonObject trends(long from, long to) throws Exception {
            var reply = fetch("traffic/trends?fromMs=" + from + "&toMs=" + to + "&resolutionSeconds=1&metric=GATEWAY_REQUESTS", true);
            assertEquals(200, reply.statusCode());
            return new JsonObject(reply.body()).getJsonObject("history");
        }

        JsonObject ip(String period) throws Exception {
            var reply = fetch("traffic/unique-ip?grain=daily&period=" + period, true);
            assertEquals(200, reply.statusCode());
            return new JsonObject(reply.body());
        }

        @Override public void close() { http.close(); }
    }
}
