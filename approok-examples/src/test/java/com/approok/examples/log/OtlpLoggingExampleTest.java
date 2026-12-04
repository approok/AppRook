package com.approok.examples.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.LinkedBlockingQueue;

import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OtlpLoggingExampleTest {
    private static final String CONFIG = "/examples/log/logging-otlp.json";

    @Test
    void publishesTheApprovedInvoiceEventWithOnlyJsonConfiguration(@TempDir Path directory) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, new String[0]);
        settings.remove("exportPolicy");
        assertInvoiceEvent(runExample(directory, settings));
    }

    @Test
    void rewritesTheExternalInvoiceLogAndKeepsTheOriginalInAllLogs(@TempDir Path directory) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, new String[0]);
        assertInvoiceEvent(runExample(directory, settings));
    }

    @Test
    void stillRequiresApprovalForTheRewrittenExternalMessage(@TempDir Path directory) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, new String[0]);
        var logger = settings.getJsonObject("loggerConfig");
        var otlp = logger.getJsonObject("otlp");
        otlp.remove("approvedMessages");
        settings.put("loggerConfig", logger.put("otlp", otlp));

        var record = singleRecord(runExample(directory, settings));
        assertEquals("[message omitted]", record.getJsonObject("body").getString("stringValue"));
        assertFalse(record.getJsonArray("attributes").encode().contains("invoice.import.started"));
    }

    @Test
    void rejectsOnlyTheExternalInvoiceLog(@TempDir Path directory) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, new String[0]).put("exportPolicy", "REJECT");
        assertTrue(runExample(directory, settings).isEmpty());
    }

    private static LinkedBlockingQueue<String> runExample(Path directory, JsonObject settings) throws Exception {
        var received = new LinkedBlockingQueue<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/logs", exchange -> {
            try (exchange) {
                received.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try {
            var logger = settings.getJsonObject("loggerConfig");
            var otlp = logger.getJsonObject("otlp");
            otlp.put("endpoint", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1/logs");
            settings.put("loggerConfig", logger.put("otlp", otlp));
            Path config = Files.writeString(directory.resolve("logging-otlp.json"), settings.encode());
            // The example checks the original message through the actual /allLogs endpoint.
            OtlpLoggingExample.main(new String[] {"-c", "--f", config.toString()});
            return received;
        } finally {
            server.stop(0);
        }
    }

    private static void assertInvoiceEvent(LinkedBlockingQueue<String> received) {
        var record = singleRecord(received);
        assertEquals("Started the invoice import", record.getJsonObject("body").getString("stringValue"));
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", record.getString("traceId"));
        assertTrue(record.getJsonArray("attributes").encode().contains("invoice.import.started"));
    }

    private static JsonObject singleRecord(LinkedBlockingQueue<String> received) {
        assertEquals(1, received.size());
        String payload = received.poll();
        assertNotNull(payload);
        assertFalse(payload.contains("customer@example.test"));
        var resource = new JsonObject(payload).getJsonArray("resourceLogs").getJsonObject(0);
        var records = resource.getJsonArray("scopeLogs").getJsonObject(0).getJsonArray("logRecords");
        assertEquals(1, records.size());
        return records.getJsonObject(0);
    }
}
