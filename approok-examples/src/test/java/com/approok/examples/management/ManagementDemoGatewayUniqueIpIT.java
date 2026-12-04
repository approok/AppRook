package com.approok.examples.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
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
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonObject;

class ManagementDemoGatewayUniqueIpIT {
    private static final String ADMIN = "gateway-unique-test-admin";

    @Test
    void countsRealPeersOnTwoGatewayJvmsAcrossDaysAndReopensHistory(@TempDir Path scratch) throws Exception {
        Path clock = scratch.resolve("calendar.txt");
        Files.writeString(clock, "2026-03-01T00:00:00Z");
        Path keyFile = scratch.resolve("shared.key");
        byte[] key = new byte[32];
        new java.util.Random(1410).nextBytes(key); // Deterministic integration fixture, separate from deployment keys.
        Files.write(keyFile, key);
        Path alternate = scratch.resolve("alternate.key");
        key[0] ^= 1;
        Files.write(alternate, key);
        key[0] ^= 1;
        Path checkpoint = scratch.resolve("history");
        var unique = new JsonObject().put("dailyEnabled", true).put("monthlyEnabled", true).put("pollIntervalMs", 500)
                .put("directory", checkpoint.toString()).put("keyFile", keyFile.toString());
        var shared = new JsonObject().put("schemaVersion", 1).put("gatewayUniqueIp", unique);
        var env = Map.of("APPROOK_DEMO_TELEMETRY_CONFIG", shared.encode(), "APPROOK_DEMO_SECOND_GATEWAY", "true",
                "APPROOK_DEMO_CALENDAR_CLOCK_FILE", clock.toString());
        String password = UUID.randomUUID().toString();

        int firstBase = ManagementDemoSetupIT.findPortRange();
        Path first = scratch.resolve("first");
        var liveLog = scratch.resolve("first.log");
        var live = ManagementDemoSetupIT.startDemo(firstBase, first, liveLog, env);
        boolean secondAddress;
        try {
            ManagementDemoSetupIT.awaitReady(live, liveLog);
            try (var api = new Api(firstBase, first, password)) {
                api.setup(first, password);
                assertEquals(401, api.fetch("DAILY", "2026-03-01", null, false).statusCode());
                hitBoth(firstBase);
                await(api, "DAILY", "2026-03-01", null, report -> matches(report, 1, 2, "ok"));
                switchDay(clock, "2026-03-02T12:00:00Z");
                hitBoth(firstBase);
                await(api, "DAILY", "2026-03-02", null, report -> matches(report, 1, 2, "ok"));
                await(api, "DAILY", "2026-03-01", null, report -> matches(report, 1, 2, "ok"));
                await(api, "MONTHLY", "2026-03", null, report -> matches(report, 1, 2, "ok"));
                for (String gateway : new String[] {"gateway", "gateway2"}) {
                    await(api, "DAILY", "2026-03-01", gateway, report -> matches(report, 1, 1, "ok"));
                    await(api, "DAILY", "2026-03-02", gateway, report -> matches(report, 1, 1, "ok"));
                    await(api, "MONTHLY", "2026-03", gateway, report -> matches(report, 1, 1, "ok"));
                }
                secondAddress = hit(firstBase + 6, "127.0.0.2");
                if (secondAddress) {
                    await(api, "DAILY", "2026-03-02", "gateway2", report -> matches(report, 2, 1, "ok"));
                    await(api, "MONTHLY", "2026-03", null, report -> matches(report, 2, 2, "ok"));
                }
                System.out.printf("Unique IP demo Management=%d, Gateways=%d/%d: daily 1/1, monthly union 1, second real peer %s%n",
                        firstBase + 5, firstBase + 1, firstBase + 6, secondAddress ? "raised union to 2" : "loopback bind unavailable");
            }
        } finally { ManagementDemoSetupIT.stopDemo(live, first); }
        assertEquals(0, live.exitValue());
        String persisted = Files.readString(checkpoint.resolve("gateway-unique-ip.json"));
        assertFalse(persisted.contains("127.0.0."));
        assertFalse(persisted.contains(Base64.getEncoder().encodeToString(key)));

        int restartBase = ManagementDemoSetupIT.findPortRange();
        Path restart = scratch.resolve("restarted");
        Path restartLog = scratch.resolve("restarted.log");
        var changed = new HashMap<>(env);
        changed.put("APPROOK_DEMO_GATEWAY2_SOURCE_KEY_FILE", alternate.toString());
        var restarted = ManagementDemoSetupIT.startDemo(restartBase, restart, restartLog, changed, first.resolve(DemoManagement.USER_FILE).toString());
        try {
            ManagementDemoSetupIT.awaitReady(restarted, restartLog);
            try (var api = new Api(restartBase, restart, password)) {
                await(api, "DAILY", "2026-03-01", null, report -> matches(report, 1, 2, "ok"));
                hitBoth(restartBase);
                var conflict = await(api, "MONTHLY", "2026-03", null, report -> "incompatible".equals(report.getString("status")));
                assertNull(conflict.getLong("estimate"));
                await(api, "MONTHLY", "2026-03", "gateway", report -> matches(report, 1, 1, "ok"));
                System.out.printf("Unique IP restart Management=%d: prior closed day 1, reused Gateway profile 1, rotated cluster incompatible%n",
                        restartBase + 5);
            }
        } finally { ManagementDemoSetupIT.stopDemo(restarted, restart); }
        assertEquals(0, restarted.exitValue());
    }

    private static boolean matches(JsonObject result, long estimate, int observed, String status) {
        return result.getBoolean("approximate", false) && result.getLong("estimate", -1) == estimate
                && result.getInteger("observedGateways", 0) == observed && status.equals(result.getString("status"));
    }

    private static JsonObject await(Api api, String grain, String period, String gateway, Predicate<JsonObject> expected) throws Exception {
        var deadline = System.nanoTime() + Duration.ofSeconds(22).toNanos();
        JsonObject result;
        do {
            var reply = api.fetch(grain, period, gateway, true);
            assertEquals(200, reply.statusCode(), reply.body());
            assertFalse(reply.body().contains("registers") || reply.body().contains("epochTag") || reply.body().contains("127.0.0."));
            result = new JsonObject(reply.body());
            if (expected.test(result)) return result;
            Thread.sleep(Duration.ofMillis(200));
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Unexpected estimate for " + grain + " " + period + " gateway=" + gateway + ": " + result.encode());
    }

    private static void switchDay(Path clock, String value) throws IOException, InterruptedException {
        Path staging = clock.resolveSibling("calendar.tmp");
        Files.writeString(staging, value);
        for (int attempt = 0; ; attempt++) {
            try {
                Files.move(staging, clock, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                return;
            } catch (FileSystemException busy) {
                if (attempt >= 20) throw busy;
                Thread.sleep(Duration.ofMillis(100));
            }
        }
    }

    private static void hitBoth(int base) throws IOException {
        assertTrue(hit(base + 1, "127.0.0.1"));
        assertTrue(hit(base + 6, "127.0.0.1"));
    }

    private static boolean hit(int port, String source) throws IOException {
        try (var socket = new Socket()) {
            try { socket.bind(new InetSocketAddress(InetAddress.getByName(source), 0)); }
            catch (BindException unavailable) { return false; }
            socket.connect(new InetSocketAddress("127.0.0.1", port), 5000);
            socket.setSoTimeout(8000);
            socket.getOutputStream().write(("GET /api/orders/status HTTP/1.1\r\nHost: 127.0.0.1:" + port
                    + "\r\nX-Forwarded-For: 198.51.100.42\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            String status = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII)).readLine();
            assertTrue(status != null && status.contains(" 200 "), String.valueOf(status));
            return true;
        }
    }

    private static final class Api implements AutoCloseable {
        private final String origin;
        private final HttpClient client;
        private final String basic;

        private Api(int base, Path run, String password) throws Exception {
            origin = "https://127.0.0.1:" + (base + 5);
            client = HttpClient.newBuilder().sslContext(DemoProbe.trustCertificate(run.resolve("management-cert.pem")))
                    .connectTimeout(Duration.ofSeconds(5)).build();
            basic = "Basic " + Base64.getEncoder().encodeToString((ADMIN + ":" + password).getBytes(StandardCharsets.UTF_8));
        }

        private void setup(Path run, String password) throws Exception {
            String code = Files.readString(run.resolve(DemoManagement.SETUP_CODE_FILE)).strip();
            assertEquals(303, ManagementDemoSetupIT.submit(client, origin, code, ADMIN, password));
        }

        private HttpResponse<String> fetch(String grain, String period, String gateway, boolean authorized) throws Exception {
            var request = HttpRequest.newBuilder(URI.create(origin + "/mgt/traffic/unique-ip?grain=" + grain + "&period=" + period
                    + (gateway == null ? "" : "&gatewayId=" + gateway))).timeout(Duration.ofSeconds(6)).GET();
            if (authorized) request.header("Authorization", basic);
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }

        @Override public void close() { client.close(); }
    }
}
