package com.approok.examples.log;

import static org.junit.jupiter.api.Assertions.*;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.AsyncResult;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.examples.support.ConfiguredStandalone;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.log.WebLogOutputProvider;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

class WebLogShutdownExampleTest {
    @Test void configuredWebOutputDrainsTheFinalBatchBeforeRuntimeShutdownCompletes() throws Exception {
        var received = new CompletableFuture<JsonArray>();
        var reply = new CountDownLatch(1);
        var sink = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        sink.createContext("/collect", exchange -> {
            try (exchange) {
                received.complete(new JsonArray(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
                try {
                    if (reply.await(4, TimeUnit.SECONDS)) exchange.sendResponseHeaders(200, -1);
                    else exchange.sendResponseHeaders(503, -1);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        sink.start();
        try (var launcher = new ConfiguredStandalone(config(sink))) {
            var app = (RestAPIApplication) launcher.start();
            var output = (WebLogOutputProvider) app.logger().logOutputProviders().getFirst();
            try {
                for (int i = 0; i < 7; i++) app.logger().info("audit-shutdown-" + i);
                assertFalse(received.isDone());
                var stopped = new CompletableFuture<AsyncResult<Void>>();
                app.stopApplication(stopped::complete);
                var batch = received.get(4, TimeUnit.SECONDS);
                for (int i = 0; i < 7; i++) {
                    String expected = "audit-shutdown-" + i;
                    assertTrue(batch.streamAsJsonObject().anyMatch(log -> expected.equals(log.getString("message"))));
                }
                var progress = new CompletableFuture<Void>();
                app.runOnContext(ignored -> progress.complete(null));
                progress.get(2, TimeUnit.SECONDS);
                assertFalse(stopped.isDone(), "the sink has not acknowledged the remaining records");
                assertTrue(output.writeLog(new Log(LogLevel.INFO, "after stop")).failed());
                assertSame(output.closeAsync(), output.closeAsync());
                reply.countDown();
                var result = stopped.get(6, TimeUnit.SECONDS);
                assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
                assertTrue(output.getLogQueue().isEmpty());
                assertTrue(output.closeAsync().succeeded());
            } finally {
                reply.countDown();
                ExampleSupport.await(output.closeAsync());
            }
        } finally {
            sink.stop(0);
        }
    }

    @Test void aRejectedFinalPostDoesNotPreventTheRuntimeFromStopping() throws Exception {
        var sink = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        sink.createContext("/collect", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(503, -1);
            }
        });
        sink.start();
        try (var launcher = new ConfiguredStandalone(config(sink))) {
            var app = (RestAPIApplication) launcher.start();
            app.logger().info("audit-stopping");
            var stopped = new CompletableFuture<AsyncResult<Void>>();
            app.stopApplication(stopped::complete);
            assertTrue(stopped.get(8, TimeUnit.SECONDS).failed());
            assertFalse(app.webServer().isListening());
            var output = (WebLogOutputProvider) app.logger().logOutputProviders().getFirst();
            assertTrue(output.closeAsync().failed());
        } finally {
            sink.stop(0);
        }
    }

    @Test void aStalledCollectorCannotKeepTheRuntimeStoppingIndefinitely() throws Exception {
        var reached = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var sink = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 1);
        sink.createContext("/collect", exchange -> {
            try (exchange) {
                exchange.getRequestBody().readAllBytes();
                reached.countDown();
                try { release.await(12, TimeUnit.SECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
        });
        sink.start();
        try (var launcher = new ConfiguredStandalone(config(sink))) {
            var app = (RestAPIApplication) launcher.start();
            app.logger().info("audit-stalled");
            var stopped = new CompletableFuture<AsyncResult<Void>>();
            app.stopApplication(stopped::complete);
            assertTrue(reached.await(3, TimeUnit.SECONDS));
            var result = stopped.get(8, TimeUnit.SECONDS);
            assertInstanceOf(java.util.concurrent.TimeoutException.class, result.cause());
            assertFalse(app.webServer().isListening());
        } finally {
            release.countDown();
            sink.stop(0);
        }
    }

    private static JsonObject config(HttpServer sink) throws Exception {
        var settings = ExampleSupport.readConfig("/examples/observability/prometheus.json", new String[0]);
        settings.getJsonObject("metricsConfig").put("enabled", false);
        return settings.put("logger", new JsonObject().put("providers", new JsonArray().add(new JsonObject()
                .put("type", "WEB").put("batchLogSize", 256)
                .put("logCollectorUrl", "http://127.0.0.1:" + sink.getAddress().getPort() + "/collect"))));
    }
}
