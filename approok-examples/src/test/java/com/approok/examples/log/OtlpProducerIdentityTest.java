package com.approok.examples.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import com.approok.core.SslConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.examples.support.ExampleSupport;
import com.approok.examples.support.LoopbackTls;
import com.approok.log.LoggerApplication;
import com.approok.log.config.LoggerConfig;
import com.approok.security.OAuthAccessTokens;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.config.OAuthResourceServerConfig;
import com.sun.net.httpserver.HttpServer;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ResourceLock;

class OtlpProducerIdentityTest {
    private static final String HOST = "127.0.0.1";
    private static final String AUDIENCE = "approok-log";
    private static final String SCOPE = "logs:write";
    private static final String FALLBACK = "shared-log-service";
    private static final String INVOICE_CLIENT = "invoice-client";
    private static final String STOCK_CLIENT = "stock-client";
    private static final String INVOICE_SERVICE = "invoice-importer";
    private static final String STOCK_SERVICE = "stock-worker";

    @Test
    @ResourceLock("defaultSSLContext")
    void attributesTwoVerifiedProducersAndKeepsUnverifiedSourcesOnTheFallback() throws Exception {
        var pairs = KeyPairGenerator.getInstance("RSA");
        pairs.initialize(2048);
        var signingKeys = pairs.generateKeyPair();
        var publicKey = (RSAPublicKey) signingKeys.getPublic();
        var privateKey = (RSAPrivateKey) signingKeys.getPrivate();
        String kid = OAuthAccessTokens.keyId(publicKey);
        var jwks = new JsonObject().put("keys", new JsonArray().add(OAuthAccessTokens.publicJwk(publicKey, kid)));
        var batches = new LinkedBlockingQueue<String>();
        var previousTls = SSLContext.getDefault();

        try (var tls = LoopbackTls.create();
                var forwarding = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            var credentials = tls.serverConfig();
            var trust = sslContext(credentials, false);
            SSLContext.setDefault(trust);
            var issuer = HttpsServer.create(new InetSocketAddress(HOST, 0), 0);
            issuer.setHttpsConfigurator(new HttpsConfigurator(sslContext(credentials, true)));
            issuer.createContext("/jwks", exchange -> {
                try (exchange) {
                    byte[] body = jwks.encode().getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            });
            var capture = HttpServer.create(new InetSocketAddress(HOST, 0), 0);
            addCollectorCapture(capture, batches, forwarding);
            issuer.start();
            capture.start();
            try (var producer = HttpClient.newBuilder().sslContext(trust).proxy(HttpClient.Builder.NO_PROXY).build()) {
                String issuerUrl = "https://" + HOST + ":" + issuer.getAddress().getPort();
                var app = new LoggerApplication("producer-identity-test", ExampleSupport.appRookConfig());
                var endpoint = HttpServerConfig.of(HOST, 0, "/log");
                endpoint.setWorkerThreads(1);
                endpoint.setSsl(true);
                endpoint.setSslConfiguration(credentials);
                endpoint.getHttpSecurityConfig().setOauthResourceServer(new OAuthResourceServerConfig(
                        issuerUrl, AUDIENCE, issuerUrl + "/jwks", "deny", List.of(
                                new OAuthResourceServerConfig.Route("POST", "/log/addLog", List.of(SCOPE)))));
                app.setEndPointConfig(endpoint);
                app.setLoggerConfig(loggingConfig(capture));
                try {
                    ExampleSupport.deploy(app);
                    var logUrl = URI.create("https://" + HOST + ":" + endpoint.getPort() + "/log/addLog");
                    String invoice = OAuthAccessTokens.signClientCredentials(publicKey, privateKey, kid,
                            issuerUrl, AUDIENCE, INVOICE_CLIENT, SCOPE, 60);
                    String stock = OAuthAccessTokens.signClientCredentials(publicKey, privateKey, kid,
                            issuerUrl, AUDIENCE, STOCK_CLIENT, SCOPE, 60);
                    String unmapped = OAuthAccessTokens.signClientCredentials(publicKey, privateKey, kid,
                            issuerUrl, AUDIENCE, "unmapped-client", SCOPE, 60);
                    String delegated = OAuthAccessTokens.signUser(publicKey, privateKey, kid,
                            issuerUrl, AUDIENCE, INVOICE_CLIENT, INVOICE_CLIENT, SCOPE, 60);
                    String unmarked = OAuthAccessTokens.sign(publicKey, privateKey, kid,
                            issuerUrl, AUDIENCE, INVOICE_CLIENT, SCOPE, 60);
                    assertEquals(200, post(producer, logUrl, unmarked, source("Unmarked token", INVOICE_SERVICE)));
                    assertEquals(200, post(producer, logUrl, invoice, source("Invoice imported", STOCK_SERVICE)));
                    assertEquals(200, post(producer, logUrl, stock, source("Stock updated", INVOICE_SERVICE)));
                    assertEquals(200, post(producer, logUrl, unmapped, source("Unmapped producer", INVOICE_SERVICE)));
                    assertEquals(200, post(producer, logUrl, delegated, source("Delegated user", INVOICE_SERVICE)));
                    assertEquals(401, post(producer, logUrl, null, source("Unauthenticated request", INVOICE_SERVICE)));
                    app.eventBus().publish(app.getLoggerConfig().getAnnounceAddress() + "-info",
                            source("EventBus sender", STOCK_SERVICE).toJson());

                    assertEquals(Map.of("Invoice imported", INVOICE_SERVICE, "Stock updated", STOCK_SERVICE,
                            "Unmapped producer", FALLBACK, "Delegated user", FALLBACK, "EventBus sender", FALLBACK,
                            "Unmarked token", FALLBACK), servicesByMessage(batches, 6));
                    var stats = awaitResult(app, 6);
                    assertEquals(6, stats.accepted());
                    assertEquals(0, stats.dropped());
                } finally {
                    try {
                        if (app.webServer() != null) {
                            ExampleSupport.await(app.webServer().stopGracefully());
                            app.webServer().getWorkerGroup().terminationFuture().get(10, TimeUnit.SECONDS);
                        }
                    } finally {
                        ExampleSupport.shutdown(app);
                    }
                }
            } finally {
                capture.stop(0);
                issuer.stop(0);
            }
        } finally {
            SSLContext.setDefault(previousTls);
        }
    }

    private static LoggerConfig loggingConfig(HttpServer capture) {
        return LoggerConfig.of(new JsonObject().put("otlp", new JsonObject()
                .put("endpoint", "http://" + HOST + ":" + capture.getAddress().getPort() + "/v1/logs")
                .put("serviceName", FALLBACK)
                .put("oauthClientServiceNames", Map.of(INVOICE_CLIENT, INVOICE_SERVICE, STOCK_CLIENT, STOCK_SERVICE))
                .put("approvedMessages", Map.of("Invoice imported", "invoice.imported", "Stock updated", "stock.updated",
                        "Unmapped producer", "producer.fallback", "Delegated user", "producer.delegated",
                        "EventBus sender", "producer.eventbus", "Unmarked token", "producer.unknown_grant",
                        "Unauthenticated request", "producer.rejected"))));
    }

    private static void addCollectorCapture(HttpServer capture, LinkedBlockingQueue<String> batches, HttpClient client) {
        capture.createContext("/v1/logs", exchange -> {
            try (exchange) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                batches.add(body);
                // This opt-in sends the same OTLP payload to a real Collector for the Loki check.
                String collector = System.getProperty("approok.test.otlpProducerCollector");
                if (collector == null) {
                    exchange.sendResponseHeaders(200, -1);
                    return;
                }
                var request = HttpRequest.newBuilder(URI.create(collector)).timeout(Duration.ofSeconds(1))
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
                var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
                byte[] result = response.body();
                exchange.sendResponseHeaders(response.statusCode(), result.length > 0 ? result.length : -1);
                if (result.length > 0) exchange.getResponseBody().write(result);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static int post(HttpClient client, URI url, String bearer, Log log) throws Exception {
        var builder = HttpRequest.newBuilder(url).timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json").header("X-Client-Id", INVOICE_CLIENT);
        if (bearer != null) builder.header("Authorization", "Bearer " + bearer);
        var response = client.send(builder.POST(HttpRequest.BodyPublishers.ofString(new JsonArray().add(log.toJson()).encode()))
                .build(), HttpResponse.BodyHandlers.discarding());
        return response.statusCode();
    }

    private static Log source(String message, String name) {
        var log = new Log(LogLevel.INFO, message);
        log.setSourceName(name);
        log.setSourceHost("local-source-field");
        return log;
    }

    private static Map<String, String> servicesByMessage(LinkedBlockingQueue<String> batches, int expected) throws Exception {
        var services = new LinkedHashMap<String, String>();
        while (services.size() < expected) {
            String payload = batches.poll(5, TimeUnit.SECONDS);
            assertNotNull(payload, () -> "Missing OTLP logs " + services);
            assertFalse(payload.contains("local-source-field"));
            var resources = new JsonObject(payload).getJsonArray("resourceLogs");
            for (int i = 0; i < resources.size(); i++) {
                var resource = resources.getJsonObject(i);
                var attr = resource.getJsonObject("resource").getJsonArray("attributes").getJsonObject(0);
                assertEquals("service.name", attr.getString("key"));
                String service = attr.getJsonObject("value").getString("stringValue");
                var records = resource.getJsonArray("scopeLogs").getJsonObject(0).getJsonArray("logRecords");
                for (int j = 0; j < records.size(); j++) {
                    String message = records.getJsonObject(j).getJsonObject("body").getString("stringValue");
                    assertNull(services.put(message, service), "Duplicate OTLP log " + message);
                }
            }
        }
        return services;
    }

    private static LoggerApplication.OtlpLogExportStats awaitResult(LoggerApplication app, int count)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        do {
            var stats = app.getOtlpLogExportStats();
            if (stats.accepted() + stats.dropped() >= count) return stats;
            Thread.sleep(25);
        } while (System.nanoTime() < deadline);
        throw new AssertionError("Timed out waiting for OTLP delivery: " + app.getOtlpLogExportStats());
    }

    private static SSLContext sslContext(SslConfig credentials, boolean server) throws Exception {
        var trustStore = KeyStore.getInstance(credentials.getTrustStoreFilePath().toFile(),
                credentials.getTrustStorePassword().toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(trustStore);
        KeyManagerFactory keys = null;
        if (server) {
            var keyStore = KeyStore.getInstance(credentials.getKeyStoreFilePath().toFile(),
                    credentials.getKeyStorePassword().toCharArray());
            keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(keyStore, credentials.getKeyStorePassword().toCharArray());
        }
        var context = SSLContext.getInstance("TLS");
        context.init(keys == null ? null : keys.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }
}
