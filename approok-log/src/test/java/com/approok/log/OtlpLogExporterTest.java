package com.approok.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.log.config.OtlpLogConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

class OtlpLogExporterTest {
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    @Test
    void exportsApprovedMessagesAndTraceContextAndCountsRejections() throws Exception {
        var captured = new LinkedBlockingQueue<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/logs", exchange -> {
            try (exchange) {
                captured.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] reply = "{\"partialSuccess\":{\"rejectedLogRecords\":\"1\"}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try (var exporter = new OtlpLogExporter(config(server), null)) {
            var approved = new Log(LogLevel.INFO, "Invoice started");
            approved.setTrackingId("private-tracking-id");
            approved.setTraceparent(TRACEPARENT);
            var decoded = Log.fromJson(new JsonObject(approved.toJson().encode()));
            assertEquals(TRACEPARENT, decoded.getTraceparent());
            exporter.offer(decoded);

            var privateRecord = new Log(LogLevel.ERROR, "password=private-secret");
            privateRecord.setTraceparent("private-secret");
            assertNull(privateRecord.getTraceparent());
            privateRecord.setTraceparent("00-00000000000000000000000000000000-00f067aa0ba902b7-01");
            assertNull(privateRecord.getTraceparent());
            var legacy = Log.fromJson(new JsonObject(privateRecord.toJson().encode()));
            assertNull(legacy.getTraceparent());
            exporter.offer(legacy);
            exporter.offer(new Log(LogLevel.AUDIT, "private-audit-data"));

            String payload = captured.poll(3, TimeUnit.SECONDS);
            assertNotNull(payload);
            assertFalse(payload.contains("private-"));
            var scopeLogs = new JsonObject(payload).getJsonArray("resourceLogs").getJsonObject(0).getJsonArray("scopeLogs");
            var records = scopeLogs.getJsonObject(0).getJsonArray("logRecords");
            assertEquals(2, records.size());
            var exported = records.getJsonObject(0);
            assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", exported.getString("traceId"));
            assertEquals("00f067aa0ba902b7", exported.getString("spanId"));
            assertEquals(1, exported.getInteger("flags"));
            assertEquals("Invoice started", exported.getJsonObject("body").getString("stringValue"));
            assertTrue(exported.getJsonArray("attributes").encode().contains("invoice.started"));
            assertEquals("[message omitted]", records.getJsonObject(1).getJsonObject("body").getString("stringValue"));
            assertNull(records.getJsonObject(1).getString("traceId"));

            awaitOutcome(exporter, 2);
            assertEquals(1, exporter.stats().accepted());
            assertEquals(1, exporter.stats().dropped());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void stalledTargetDoesNotDelaySubmissionAndQueueCapacityIsBounded() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/logs", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200, 2);
                received.countDown();
                if (release.await(5, TimeUnit.SECONDS)) exchange.getResponseBody().write(new byte[] {'{', '}'});
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (var exporter = new OtlpLogExporter(config(server), null)) {
            var log = new Log(LogLevel.INFO, "Invoice started");
            exporter.offer(log);
            assertTrue(received.await(3, TimeUnit.SECONDS));
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> {
                for (int i = 0; i < 1_100; i++) exporter.offer(log);
            });
            assertEquals(1_024, exporter.stats().queued());
            assertEquals(76, exporter.stats().dropped());
            awaitOutcome(exporter, 77);
            assertEquals(0, exporter.stats().accepted());
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    private static void awaitOutcome(OtlpLogExporter exporter, long expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (System.nanoTime() < deadline) {
            var stats = exporter.stats();
            if (stats.accepted() + stats.dropped() >= expected) return;
            Thread.sleep(10);
        }
        throw new AssertionError("Timed out waiting for the OTLP result: " + exporter.stats());
    }

    private static OtlpLogConfig config(HttpServer server) {
        URI endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/logs");
        JsonObject settings = new JsonObject().put("otlp", new JsonObject().put("endpoint", endpoint.toString())
                .put("serviceName", "invoice-example").put("approvedMessages", Map.of("Invoice started", "invoice.started")));
        return LoggerConfig.of(settings).getOtlp();
    }
}
