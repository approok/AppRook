package com.approok.examples.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Promise;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ConfiguredStandalone;
import com.approok.examples.support.ExampleSupport;
import com.approok.observability.HealthCheckProvider;
import com.approok.web.app.RestAPIApplication;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpServer;
import org.junit.jupiter.api.Test;

class HealthCheckExampleTest {
    @Test
    void invoiceReadinessTracksTrafficDependenciesEvenWhenTheCollectorIsDown() throws Exception {
        int healthPort;
        int collectorPort;
        try (var healthSocket = localSocket(); var collectorSocket = localSocket()) {
            healthPort = healthSocket.getLocalPort();
            collectorPort = collectorSocket.getLocalPort();
        }
        var config = config(healthPort, true);
        var tracing = config.getJsonObject("tracingConfig").put("enabled", true)
                .put("endpoint", base(collectorPort) + "/v1/traces");
        config.put("tracingConfig", tracing);
        String health = base(healthPort);
        try (var client = HttpClient.newHttpClient(); var launcher = new ConfiguredStandalone(config)) {
            var app = (RestAPIApplication) launcher.start();
            try {
                assertEquals(200, status(client, health + "/livez"));
                assertEquals(503, status(client, health + "/readyz"));
                assertEquals(404, status(client, health + "/readyz/other"));

                PrometheusMetricsExample.installInvoiceRoute(app);
                assertEquals(200, status(client, health + "/readyz"));
                assertEquals(200, status(client, base(app.getEndPointConfig().getPort()) + "/invoices/import"));
                assertEquals(200, status(client, health + "/readyz"));

                app.eventBus().removeConsumer(PrometheusMetricsExample.TOPIC);
                assertEquals(503, status(client, health + "/readyz"));
                assertEquals(200, status(client, health + "/livez"));
                app.eventBus().consumer(PrometheusMetricsExample.TOPIC, request -> request.replySuccess(new JsonObject().put("imported", true)));
                assertEquals(200, status(client, health + "/readyz"));

                PrometheusMetricsExample.stopHttp(app);
                assertEquals(503, status(client, health + "/readyz"));
                assertEquals(200, status(client, health + "/livez"));
                ExampleSupport.<Void>await(app::stopApplication);
                var contextStillRunning = new CompletableFuture<Void>();
                app.runOnContext(ignored -> contextStillRunning.complete(null));
                contextStillRunning.get(3, TimeUnit.SECONDS);
                awaitProbeClose(healthPort);
            } finally {
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    @Test
    void concurrentProbesReportAnUnresponsiveContextWithinOneTimeoutWindow() throws Exception {
        int healthPort = unusedPort();
        String health = base(healthPort);
        var release = new CompletableFuture<Void>();
        var settings = config(healthPort, true);
        settings.getJsonObject("healthConfig").put("timeoutMs", 500);
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
                var launcher = new ConfiguredStandalone(settings)) {
            var app = (RestAPIApplication) launcher.start();
            try {
                PrometheusMetricsExample.installInvoiceRoute(app);
                assertEquals(200, status(client, health + "/readyz"));
                var entered = new CompletableFuture<Void>();
                app.runOnContext(ignored -> {
                    entered.complete(null);
                    release.join();
                });
                entered.get(3, TimeUnit.SECONDS);
                var probes = Stream.of("/livez", "/readyz", "/livez", "/readyz")
                        .map(path -> client.sendAsync(request(health + path), HttpResponse.BodyHandlers.ofString()))
                        .toList();
                // Allow CI scheduling margin while still rejecting four sequential 500 ms waits.
                CompletableFuture.allOf(probes.toArray(CompletableFuture[]::new)).get(1_250, TimeUnit.MILLISECONDS);
                for (var probe : probes) {
                    var response = probe.join();
                    assertEquals(503, response.statusCode());
                    assertEquals("DOWN", new JsonObject(response.body()).getString("status"));
                }
                release.complete(null);
                assertEquals(200, status(client, health + "/readyz"));
                assertEquals(200, status(client, health + "/livez"));
            } finally {
                release.complete(null);
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    @Test
    void serializesApplicationReadinessCallbacksWithoutDelayingLiveness() throws Exception {
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var active = new AtomicBoolean();
        try (var client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
                var launcher = new ConfiguredStandalone(config(unusedPort(), false))) {
            var app = (RestAPIApplication) launcher.start();
            try (var provider = HealthCheckProvider.start(app, new JsonObject().put("port", 0), () -> {
                if (!active.compareAndSet(false, true)) return false;
                try {
                    entered.complete(null);
                    release.join();
                    return true;
                } finally {
                    active.set(false);
                }
            })) {
                provider.deployed();
                String health = base(provider.address().getPort());
                try {
                    var ready = request(health + "/readyz");
                    var first = client.sendAsync(ready, HttpResponse.BodyHandlers.discarding());
                    entered.get(3, TimeUnit.SECONDS);
                    var second = client.sendAsync(ready, HttpResponse.BodyHandlers.discarding());

                    assertEquals(200, status(client, health + "/livez"));
                    assertThrows(TimeoutException.class, () -> second.get(250, TimeUnit.MILLISECONDS));
                    release.complete(null);

                    assertEquals(200, first.get(3, TimeUnit.SECONDS).statusCode());
                    assertEquals(200, second.get(3, TimeUnit.SECONDS).statusCode());
                } finally {
                    release.complete(null);
                }
            } finally {
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    @Test
    void disabledHealthKeepsThePortClosed() throws Exception {
        int port = unusedPort();
        try (var client = HttpClient.newHttpClient(); var launcher = new ConfiguredStandalone(config(port, false))) {
            var app = (RestAPIApplication) launcher.start();
            try {
                PrometheusMetricsExample.installInvoiceRoute(app);
                assertEquals(200, status(client, base(app.getEndPointConfig().getPort()) + "/invoices/import"));
                assertThrows(IOException.class, () -> status(client, base(port) + "/livez"));
            } finally {
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    @Test
    void invoiceTrafficContinuesWhenTheProbePortIsOccupied() throws Exception {
        try (var occupied = localSocket(); var client = HttpClient.newHttpClient();
                var launcher = new ConfiguredStandalone(config(occupied.getLocalPort(), true))) {
            var app = (RestAPIApplication) launcher.start();
            try {
                PrometheusMetricsExample.installInvoiceRoute(app);
                assertEquals(200, status(client, base(app.getEndPointConfig().getPort()) + "/invoices/import"));
            } finally {
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    @Test
    void readinessDropsAtTheStartOfGracefulDrainWhileLivenessStaysUp() throws Exception {
        int port = unusedPort();
        String health = base(port);
        var drainStarted = new CompletableFuture<Void>();
        var finishDrain = Promise.<Void>promise();
        try (var client = HttpClient.newHttpClient(); var launcher = new ConfiguredStandalone(config(port, true))) {
            var app = (RestAPIApplication) launcher.start();
            var server = app.webServer();
            try {
                PrometheusMetricsExample.installInvoiceRoute(app);
                assertProbe(client, health + "/readyz", 200, "UP");
                server.beforeStop(() -> {
                    drainStarted.complete(null);
                    return finishDrain.future();
                });
                var stopped = new CompletableFuture<AsyncResult<Void>>();
                app.stopApplication(stopped::complete);
                drainStarted.get(3, TimeUnit.SECONDS);
                assertTrue(server.isListening());
                assertFalse(server.isAcceptingTraffic());
                assertProbe(client, health + "/readyz", 503, "DOWN");
                assertProbe(client, health + "/livez", 200, "UP");
                assertFalse(stopped.isDone());
                finishDrain.complete();
                assertTrue(stopped.get(10, TimeUnit.SECONDS).succeeded());
                assertFalse(server.isListening());
                awaitProbeClose(port);
            } finally {
                finishDrain.tryComplete();
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    @Test
    void auxiliaryHttpListenerCannotKeepAnUnavailableInvoiceEndpointReady() throws Exception {
        int port = unusedPort();
        String health = base(port);
        try (var client = HttpClient.newHttpClient(); var launcher = new ConfiguredStandalone(config(port, true))) {
            var app = (RestAPIApplication) launcher.start();
            var auxiliaryConfig = new HttpServerConfig().setHost("127.0.0.1").setPort(0);
            auxiliaryConfig.setWorkerThreads(1);
            var auxiliary = new HttpServer(app, auxiliaryConfig);
            try {
                PrometheusMetricsExample.installInvoiceRoute(app);
                ExampleSupport.await(auxiliary::listen);
                assertEquals(200, status(client, health + "/readyz"));

                PrometheusMetricsExample.stopHttp(app);
                assertTrue(auxiliary.isListening());
                assertEquals(503, status(client, health + "/readyz"));
                assertEquals(200, status(client, health + "/livez"));
            } finally {
                ExampleSupport.await(auxiliary.stopGracefully());
                auxiliary.getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    private static JsonObject config(int port, boolean enabled) throws IOException {
        var config = ExampleSupport.readConfig("/examples/observability/health-invoice.json", new String[0]);
        config.put("tracingConfig", config.getJsonObject("tracingConfig").put("enabled", false));
        return config.put("healthConfig", config.getJsonObject("healthConfig").put("port", port).put("enabled", enabled));
    }

    private static int status(HttpClient client, String url) throws IOException, InterruptedException {
        return client.send(request(url), HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private static HttpRequest request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(3)).build();
    }

    private static void assertProbe(HttpClient client, String url, int expectedCode, String expectedState) throws Exception {
        var response = client.sendAsync(request(url), HttpResponse.BodyHandlers.ofString());
        try {
            var complete = response.get(3, TimeUnit.SECONDS);
            assertEquals(expectedCode, complete.statusCode());
            assertEquals(expectedState, new JsonObject(complete.body()).getString("status"));
        } finally {
            if (!response.isDone()) response.cancel(true);
        }
    }

    private static void awaitProbeClose(int port) throws Exception {
        var address = new InetSocketAddress("127.0.0.1", port);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        IOException lastConnectFailure = null;
        long remaining;
        while ((remaining = deadline - System.nanoTime()) > 0) {
            try (var socket = new Socket()) {
                try {
                    socket.connect(address, (int) Math.max(1, TimeUnit.NANOSECONDS.toMillis(remaining)));
                } catch (ConnectException refused) {
                    return;
                } catch (SocketException | SocketTimeoutException inconclusive) {
                    // A fresh handshake can race listener shutdown. Require a later refusal.
                    lastConnectFailure = inconclusive;
                }
            }
            TimeUnit.NANOSECONDS.sleep(Math.min(deadline - System.nanoTime(), TimeUnit.MILLISECONDS.toNanos(25)));
        }
        throw new AssertionError("The health listener did not refuse a new connection after runtime stop", lastConnectFailure);
    }

    private static ServerSocket localSocket() throws IOException {
        return new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"));
    }

    private static int unusedPort() throws IOException {
        try (var socket = localSocket()) {
            return socket.getLocalPort();
        }
    }

    private static String base(int port) {
        return "http://127.0.0.1:" + port;
    }
}
