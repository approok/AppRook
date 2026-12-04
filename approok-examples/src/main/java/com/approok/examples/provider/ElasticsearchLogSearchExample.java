package com.approok.examples.provider;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.async.AsyncResult;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.examples.support.ExampleSupport;
import com.approok.provider.core.logsearch.LogSearchConnectionOptions;
import com.approok.provider.core.logsearch.LogSearchPage;
import com.approok.provider.core.logsearch.LogSearchProvider;
import com.approok.provider.core.logsearch.LogSearchQuery;
import com.approok.provider.elasticsearch.ElasticsearchLogSearchProvider;

/**
 * Indexes AppRook log documents in a disposable local Elasticsearch index and verifies
 * that an analyzed text search and an exact level filter return the expected IDs in order.
 */
public final class ElasticsearchLogSearchExample {

    private static final String CONFIG = "/examples/provider/elasticsearch.json";

    private ElasticsearchLogSearchExample() {
    }

    /**
     * Creates a fresh log index, writes two matching documents and two controls, and
     * checks the search hits. The launcher closes the provider and deletes its test index.
     *
     * @param args empty for bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if settings, indexing, search, verification or cleanup fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        int port = settings.getInteger("port", 9200);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Use an Elasticsearch port between 1 and 65535");
        }
        String password = System.getenv("ES_PASSWORD");
        if (password == null || password.isEmpty()) {
            throw new IllegalArgumentException("Set ES_PASSWORD for the local Elasticsearch user");
        }
        String index = "approok-example-logs-" + UUID.randomUUID();
        var options = new LogSearchConnectionOptions(URI.create("http://127.0.0.1:" + port), index)
                .withBasicAuth(System.getenv().getOrDefault("ES_USER", "elastic"), password);
        LogSearchProvider provider =
                ExampleSupport.await(reply -> ElasticsearchLogSearchProvider.open(options, null, reply));
        try (AutoCloseable removeIndex = () -> deleteIndex(options);
                AutoCloseable closeProvider = () -> closeProvider(provider)) {
            ExampleSupport.<Void>await(provider::createIndex);
            Instant time = Instant.now();
            indexLog(provider, "payment-retry", LogLevel.ERROR, "Payment gateway retry failed", time);
            indexLog(provider, "payment-timeout", LogLevel.ERROR, "Payment gateway timed out", time.plusSeconds(1));
            indexLog(provider, "payment-ok", LogLevel.INFO, "Payment gateway accepted the request", time.plusSeconds(2));
            indexLog(provider, "payment-ledger", LogLevel.ERROR, "Payment ledger write failed", time.plusSeconds(3));

            var query = new LogSearchQuery("payment GATEWAY", Set.of(LogLevel.ERROR), null, null, null, null, 10, null);
            LogSearchPage page = ExampleSupport.await(reply -> provider.search(query, reply));
            List<String> actual = page.hits().stream().map(LogSearchPage.Hit::id).toList();
            List<String> expected = List.of("payment-timeout", "payment-retry");
            if (!actual.equals(expected) || page.next() != null) {
                throw new IllegalStateException("Expected " + expected + " with no further page, got " + actual);
            }
            System.out.println("Elasticsearch search verified: " + actual + " from four indexed log documents.");
        }
    }

    private static void indexLog(LogSearchProvider provider, String id, LogLevel level, String message, Instant time)
            throws Exception {
        var log = new Log(level, message);
        log.setInstant(time);
        ExampleSupport.<Void>await(reply -> provider.index(id, log.toJson(), reply));
    }

    private static void closeProvider(LogSearchProvider provider) throws Exception {
        // Index deletion follows an in-flight request even if the launcher stopped waiting for its reply.
        var closed = new CompletableFuture<AsyncResult<Void>>();
        provider.close(closed::complete);
        var result = closed.get(32, TimeUnit.SECONDS);
        if (result.failed()) {
            throw new IOException("Could not close the Elasticsearch log search provider", result.cause());
        }
    }

    private static void deleteIndex(LogSearchConnectionOptions options) throws IOException, InterruptedException {
        // The log search provider owns document operations. The fixture uses the index administration API for cleanup.
        String credentials = options.username() + ":" + options.password();
        String token = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(options.endpoint().resolve("/" + options.index()))
                .timeout(Duration.ofSeconds(10)).header("Authorization", "Basic " + token).DELETE().build();
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5))
                .proxy(HttpClient.Builder.NO_PROXY).build()) {
            int status = client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
            if (status != 200 && status != 404) {
                throw new IOException("Elasticsearch test index cleanup returned HTTP " + status);
            }
        }
    }
}
