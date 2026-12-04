package com.approok.examples.observability;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.approok.core.json.JsonObject;
import com.approok.core.async.AsyncResult;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.examples.support.ConfiguredStandalone;
import com.approok.observability.OpenTelemetryTracingProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

class TracingConfigTest {
    @Test
    void installsTheOptionalTracerFromStartupJsonOnlyWhenEnabled() throws Exception {
        var config = config();
        try (var launcher = new ConfiguredStandalone(config)) {
            assertNull(launcher.start().tracer());
        }
        config.put("tracingConfig", new JsonObject().put("enabled", true).put("sampleRatio", 0.0));
        try (var launcher = new ConfiguredStandalone(config)) {
            assertInstanceOf(OpenTelemetryTracingProvider.class, launcher.start().tracer());
        }
    }

    @Test
    void concurrentStandaloneStopsWaitForTheSameExporterShutdownWithoutStoppingTheEventLoop() throws Exception {
        var received = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var collector = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        collector.createContext("/v1/traces", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                received.countDown();
                if (release.await(5, TimeUnit.SECONDS)) exchange.sendResponseHeaders(200, -1);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        collector.start();
        var config = config().put("tracingConfig", new JsonObject().put("enabled", true)
                .put("endpoint", "http://127.0.0.1:" + collector.getAddress().getPort() + "/v1/traces"));
        try (var launcher = new ConfiguredStandalone(config)) {
            var runtime = launcher.start();
            var tracing = (OpenTelemetryTracingProvider) runtime.tracer();
            tracing.start(RuntimeTracer.Kind.HTTP_SERVER, "GET", null).end(false);
            var first = new CompletableFuture<AsyncResult<Void>>();
            var second = new CompletableFuture<AsyncResult<Void>>();
            runtime.stopApplication(first::complete);
            assertTrue(received.await(3, TimeUnit.SECONDS));
            runtime.stopApplication(second::complete);
            assertFalse(first.isDone());
            assertFalse(second.isDone());
            release.countDown();
            var stopped = first.get(5, TimeUnit.SECONDS);
            assertTrue(stopped.succeeded());
            assertSame(stopped, second.get(5, TimeUnit.SECONDS));
            assertFalse(runtime.getContextEventLoopGroup().isShuttingDown());
            assertNull(runtime.tracer());
            assertNull(tracing.start(RuntimeTracer.Kind.HTTP_SERVER, "GET", null));
        } finally {
            release.countDown();
            collector.stop(0);
        }
    }

    private static JsonObject config() {
        return new JsonObject("""
                {
                  "type": "EventBusApp",
                  "name": "tracing-config-test",
                  "appRookConfig": {"workerThreadCount": 1, "contextThreadCount": 1},
                  "eventBusConfig": {}
                }
                """);
    }
}
