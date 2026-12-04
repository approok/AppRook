package com.approok.examples.observability;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.approok.core.json.JsonObject;
import com.approok.examples.support.ConfiguredStandalone;
import com.approok.examples.support.ExampleSupport;
import com.approok.web.app.RestAPIApplication;
import org.junit.jupiter.api.Test;

class PrometheusMetricsExampleTest {
    @Test
    void exposesLocalHttpAndConfiguredConsumerCountersWithoutCountingScrapes() throws Exception {
        int port = unusedPort();
        var settings = config(port, true);
        var metrics = settings.getJsonObject("metricsConfig");
        String quotedTopic = "quote\"\\\nnext";
        metrics.put("eventBusTopics", metrics.getJsonArray("eventBusTopics").add(quotedTopic));
        settings.put("metricsConfig", metrics);

        try (var client = HttpClient.newHttpClient(); var launcher = new ConfiguredStandalone(settings)) {
            var app = (RestAPIApplication) launcher.start();
            try {
                PrometheusMetricsExample.installInvoiceRoute(app);
                app.eventBus().consumer("private.topic", ignored -> {});
                app.eventBus().consumer(quotedTopic, ignored -> {});
                app.eventBus().publish("private.topic", new JsonObject());
                app.eventBus().publish(quotedTopic, new JsonObject());

                String invoice = base(app.getEndPointConfig().getPort()) + "/invoices/import";
                assertEquals(200, get(client, invoice).statusCode());
                assertEquals(400, get(client, invoice + "?reject=true").statusCode());

                String metricsUrl = base(port) + "/metrics";
                var scrape = get(client, metricsUrl);
                assertEquals(200, scrape.statusCode());
                assertEquals("text/plain; version=0.0.4; charset=utf-8", scrape.headers().firstValue("Content-Type").orElseThrow());
                String body = scrape.body();
                assertTrue(body.contains("# TYPE approok_http_requests_total counter\n"));
                assertSample(body, "approok_http_requests_total", "listener_kind=\"application\"", "2");
                assertSample(body, "approok_http_responses_total", "status_code=\"200\"", "1");
                assertSample(body, "approok_http_responses_total", "status_code=\"400\"", "1");
                assertSample(body, "approok_eventbus_messages_received_total", "topic=\"invoices.import\"", "2");
                assertSample(body, "approok_eventbus_message_errors_total", "topic=\"invoices.import\"", "1");
                assertSample(body, "approok_eventbus_messages_received_total", "topic=\"quote\\\"\\\\\\nnext\"", "1");
                assertFalse(body.contains("private.topic"));
                assertEquals(body, get(client, metricsUrl).body());
                assertEquals(404, get(client, metricsUrl + "/other").statusCode());
                var post = HttpRequest.newBuilder(URI.create(metricsUrl)).timeout(Duration.ofSeconds(2))
                        .POST(HttpRequest.BodyPublishers.noBody()).build();
                assertEquals(405, client.send(post, HttpResponse.BodyHandlers.discarding()).statusCode());
            } finally {
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    @Test
    void disabledMetricsDoesNotOpenTheConfiguredPort() throws Exception {
        int port = unusedPort();
        try (var client = HttpClient.newHttpClient(); var launcher = new ConfiguredStandalone(config(port, false))) {
            var app = (RestAPIApplication) launcher.start();
            try {
                PrometheusMetricsExample.installInvoiceRoute(app);
                assertEquals(200, get(client, base(app.getEndPointConfig().getPort()) + "/invoices/import").statusCode());
                assertThrows(IOException.class, () -> get(client, base(port) + "/metrics"));
            } finally {
                PrometheusMetricsExample.stopHttp(app);
            }
        }
    }

    private static JsonObject config(int port, boolean enabled) throws IOException {
        var settings = ExampleSupport.readConfig(PrometheusMetricsExample.CONFIG, new String[0]);
        var metrics = settings.getJsonObject("metricsConfig").put("port", port).put("enabled", enabled);
        return settings.put("metricsConfig", metrics);
    }

    private static int unusedPort() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private static String base(int port) {
        return "http://127.0.0.1:" + port;
    }

    private static HttpResponse<String> get(HttpClient client, String url) throws IOException, InterruptedException {
        return client.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(2)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static void assertSample(String text, String name, String label, String value) {
        assertTrue(text.lines().anyMatch(line -> line.startsWith(name + "{") && line.contains(label)
                && line.endsWith("} " + value)), () -> "Missing " + name + " " + label + " = " + value + " in:\n" + text);
    }
}
