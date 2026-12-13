package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.provider.core.logsearch.LogSearchConnectionOptions;
import com.approok.provider.core.logsearch.LogSearchPage;
import com.approok.provider.core.logsearch.LogSearchProvider;
import com.approok.provider.core.logsearch.LogSearchQuery;
import com.approok.provider.core.sql.types.ConnectionType;

class ElasticsearchLogSearchIT {
    private final String index = "approok-es-it-" + UUID.randomUUID();
    private URI endpoint;
    private String username;
    private String password;
    private LogSearchProvider provider;

    @BeforeEach
    void build() throws Exception {
        endpoint = URI.create(requiredEnvironment("APPROOK_IT_ES_URL"));
        username = requiredEnvironment("APPROOK_IT_ES_USER");
        password = requiredEnvironment("APPROOK_IT_ES_PASSWORD");
        provider = success(builder(password)::build);
        done(provider::createIndex);
    }

    @AfterEach
    void removeOwnedIndex() throws Exception {
        if (endpoint == null || password == null) return;
        try {
            if (provider != null) done(provider::close);
        } finally {
            try (var observer = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
                String auth = "Basic " + Base64.getEncoder().encodeToString(
                        (username + ":" + password).getBytes(StandardCharsets.UTF_8));
                var remove = HttpRequest.newBuilder(endpoint.resolve("/" + index)).timeout(Duration.ofSeconds(10))
                        .header("Authorization", auth).DELETE().build();
                var reply = observer.send(remove, HttpResponse.BodyHandlers.discarding());
                assertTrue(reply.statusCode() == 200 || reply.statusCode() == 404, "The test index must be deleted");
            }
        }
    }

    @Test
    void indexesAndReadsTheOriginalAppRookLog() throws Exception {
        Log log = new Log(LogLevel.ERROR, "Ödeme failed while waiting for the gateway");
        log.setInstant(Instant.ofEpochMilli(1730L));
        log.setTrackingId("payment-42");
        log.setSourceName("payment-api");
        JsonObject record = log.toJson();
        record.put("extra", new JsonObject().put("item\"code", "A-42"));
        done(handler -> provider.index("payment-event", record, handler));

        LogSearchPage page = find(new LogSearchQuery("FAILED gateway", Set.of(), null, null, null, null, 10, null));
        assertEquals(List.of("payment-event"), ids(page));
        var stored = page.hits().getFirst().log();
        assertEquals(log.getMessage(), stored.getString("message"));
        assertEquals(1730L, stored.getLong("timeStamp"));
        assertEquals("payment-42", stored.getString("trackingId"));
        assertEquals("A-42", stored.getJsonObject("extra").getString("item\"code"));
        assertNull(page.next());
    }

    @Test
    void aNewProviderSearchesTheExistingIndex() throws Exception {
        done(handler -> provider.index("reopen", record(100, LogLevel.INFO, "saved log", "orders", null, null), handler));
        done(provider::close);
        provider = success(builder(password)::build);
        assertEquals(List.of("reopen"), ids(find(emptyQuery())));
    }

    @Test
    void appliesAnalyzedTextAndExactProducerTrackingLevelAndTimeFilters() throws Exception {
        var requests = new ArrayList<CompletableFuture<AsyncResult<Void>>>();
        add(requests, "by-name", record(1000, LogLevel.ERROR, "payment gateway retry", "orders", "other-node", "target"));
        add(requests, "by-host", record(1499, LogLevel.ERROR, "gateway payment retry", "other", "orders", "target"));
        add(requests, "level", record(1400, LogLevel.INFO, "payment gateway", "orders", null, "target"));
        add(requests, "tracking", record(1200, LogLevel.ERROR, "payment gateway", "orders", null, "target-other"));
        add(requests, "source", record(1300, LogLevel.ERROR, "payment gateway", "orders-dev", null, "target"));
        add(requests, "early", record(999, LogLevel.ERROR, "payment gateway", "orders", null, "target"));
        add(requests, "upper", record(1500, LogLevel.ERROR, "payment gateway", "orders", null, "target"));
        add(requests, "text", record(1300, LogLevel.ERROR, "payment shipped", "orders", null, "target"));
        String longTrackingId = "transaction-".repeat(100);
        add(requests, "long-tracking", record(1400, LogLevel.ERROR, "long tracking value", "orders", null, longTrackingId));
        waitForIndexing(requests);

        var query = new LogSearchQuery("Payment GATEWAY", Set.of(LogLevel.ERROR), "target", "orders", 1000L, 1500L, 10, null);
        assertEquals(List.of("by-host", "by-name"), ids(find(query)));
        assertEquals(List.of("long-tracking"), ids(find(new LogSearchQuery(null, Set.of(), longTrackingId, null, null, null, 10, null))));
        assertTrue(ids(find(new LogSearchQuery("NOT gateway", Set.of(), null, null, null, null, 10, null))).isEmpty());
    }

    @Test
    void pagesByTimestampAndIdWithoutRepeatingTiedHits() throws Exception {
        var requests = new ArrayList<CompletableFuture<AsyncResult<Void>>>();
        for (String id : List.of("tied-d", "tied-b", "newer", "tied-a", "older", "tied-c")) {
            long stamp = id.equals("newer") ? 2100 : id.equals("older") ? 1900 : 2000;
            add(requests, id, record(stamp, LogLevel.INFO, "payment ready", "orders", null, null));
        }
        waitForIndexing(requests);

        var query = new LogSearchQuery("payment", Set.of(), null, null, null, null, 2, null);
        LogSearchPage first = find(query);
        assertEquals(List.of("newer", "tied-a"), ids(first));
        assertEquals(new LogSearchQuery.Cursor(2000, "tied-a"), first.next());

        LogSearchPage second = find(query.after(first.next()));
        assertEquals(List.of("tied-b", "tied-c"), ids(second));
        assertNotNull(second.next());

        LogSearchPage third = find(query.after(second.next()));
        assertEquals(List.of("tied-d", "older"), ids(third));
        assertNull(third.next(), "A full final page must not advertise an empty next page");
        assertTrue(find(query.after(new LogSearchQuery.Cursor(1900, "older"))).hits().isEmpty());
    }

    @Test
    void duplicateIdsLeaveTheOriginalLogUnchanged() throws Exception {
        done(handler -> provider.index("stable-id", record(100, LogLevel.INFO, "original", "orders", null, null), handler));
        AsyncResult<Void> duplicate = await(handler -> provider.index("stable-id",
                record(101, LogLevel.INFO, "replacement", "orders", null, null), handler));
        assertTrue(duplicate.failed());
        assertTrue(duplicate.cause().getMessage().contains("409"));
        assertEquals(List.of("stable-id"), ids(find(new LogSearchQuery("original", Set.of(), null, null, null, null, 5, null))));
    }

    @Test
    void authenticationFailureReachesTheHandler() throws Exception {
        LogSearchProvider rejected = success(builder(password + "-bad")::build);
        try {
            AsyncResult<LogSearchPage> failed = await(handler -> rejected.search(emptyQuery(), handler));
            assertTrue(failed.failed());
            assertTrue(failed.cause().getMessage().contains("401"));
        } finally {
            done(rejected::close);
        }
    }

    @Test
    void boundsPendingCallbacksAndClosesAfterSearchesDrain() throws Exception {
        AppRookConfig config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        Context context = new Context(config) { };
        provider.setContext(context);
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var results = new ArrayList<CompletableFuture<AsyncResult<LogSearchPage>>>();
        try {
            context.runOnContext(ignored -> {
                blocked.countDown();
                try { release.await(); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            });
            assertTrue(blocked.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 32; i++) {
                var result = new CompletableFuture<AsyncResult<LogSearchPage>>();
                results.add(result);
                provider.search(emptyQuery(), result::complete);
                assertFalse(result.isDone());
            }
            AsyncResult<LogSearchPage> overflow = await(handler -> provider.search(emptyQuery(), handler));
            assertTrue(overflow.cause() instanceof RejectedExecutionException);
            release.countDown();
            for (var result : results) assertTrue(result.get(25, TimeUnit.SECONDS).succeeded());
            var callback = new CompletableFuture<Boolean>();
            provider.search(emptyQuery(), result -> callback.complete(result.succeeded()
                    && context.getContextEventLoopGroup().next().inEventLoop()));
            assertTrue(callback.get(10, TimeUnit.SECONDS));
            done(provider::close);
            AsyncResult<LogSearchPage> late = await(handler -> provider.search(emptyQuery(), handler));
            assertTrue(late.failed());
        } finally {
            release.countDown();
            provider.setContext(null);
            context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    @Test
    void rejectsUnboundedInputsOnceAndReusesTheCapacity() throws Exception {
        var cyclic = new JsonObject();
        cyclic.put("cycle", cyclic);
        JsonObject deep = record(100, LogLevel.INFO, "bounded log", "orders", null, null).put("nested", cyclic);
        ElasticsearchLogSearchIT.<Void>assertRejected(handler -> provider.index("cyclic", deep, handler), "nesting");

        String large = "x".repeat(128 * 1024);
        JsonObject oversize = record(100, LogLevel.INFO, "bounded log", "orders", null, null).put("extra", large);
        for (int i = 0; i < 34; i++) {
            ElasticsearchLogSearchIT.<Void>assertRejected(handler -> provider.index("oversize", oversize, handler), "64 KiB");
        }
        LogSearchQuery query = new LogSearchQuery(large, Set.of(), null, null, null, null, 1, null);
        ElasticsearchLogSearchIT.<LogSearchPage>assertRejected(handler -> provider.search(query, handler), "64 KiB");
        var longFilter = new LogSearchQuery(null, Set.of(), large, null, null, null, 1, null);
        ElasticsearchLogSearchIT.<LogSearchPage>assertRejected(handler -> provider.search(longFilter, handler), "64 KiB");

        done(handler -> provider.index("normal", record(200, LogLevel.INFO, "ordinary log", "orders", null, null), handler));
        assertEquals(List.of("normal"), ids(find(emptyQuery())));
    }

    @Test
    void rejectsBasicAuthenticationOnRemoteHttpBeforeOpeningAClient() {
        for (String uri : List.of("http://192.0.2.1:9200", "http://localhost:9200", "http://es.example.invalid:9200")) {
            var options = new LogSearchConnectionOptions(URI.create(uri), index);
            assertThrows(IllegalArgumentException.class, () -> options.withBasicAuth("user", "example"));
        }
        for (String uri : List.of("https://es.example.invalid:9200", "http://127.0.0.1:9200", "http://[::1]:9200")) {
            var allowed = new LogSearchConnectionOptions(URI.create(uri), index).withBasicAuth("user", "example");
            assertEquals("user", allowed.username());
        }
    }

    private static <T> void assertRejected(Consumer<Handler<AsyncResult<T>>> operation, String expected) throws Exception {
        var finished = new CompletableFuture<AsyncResult<T>>();
        var callbacks = new AtomicInteger();
        operation.accept(result -> {
            callbacks.incrementAndGet();
            finished.complete(result);
        });
        AsyncResult<T> result = finished.get(8, TimeUnit.SECONDS);
        assertTrue(result.failed());
        assertTrue(result.cause().getMessage().contains(expected), () -> String.valueOf(result.cause()));
        assertEquals(1, callbacks.get());
    }

    private LogSearchProviderBuilder builder(String secret) {
        return DataSourceProviderBuilder.logSearchProvider().setConnectionType(ConnectionType.Elasticsearch)
                .setConnectionOptions(new LogSearchConnectionOptions(endpoint, index).withBasicAuth(username, secret));
    }

    private LogSearchPage find(LogSearchQuery query) throws Exception {
        return success(handler -> provider.search(query, handler));
    }

    private static LogSearchQuery emptyQuery() {
        return new LogSearchQuery(null, Set.of(), null, null, null, null, 1, null);
    }

    private static List<String> ids(LogSearchPage page) {
        return page.hits().stream().map(LogSearchPage.Hit::id).toList();
    }

    private static JsonObject record(long time, LogLevel level, String message, String source, String host, String tracking) {
        var log = new JsonObject().put("timeStamp", time).put("logLevel", level).put("message", message)
                .put("sourceName", source).put("trackingId", tracking);
        if (host != null) log.put("sourceHost", new JsonObject().put("host", host).put("port", 9200));
        return log;
    }

    private void add(List<CompletableFuture<AsyncResult<Void>>> requests, String id, JsonObject record) {
        var result = new CompletableFuture<AsyncResult<Void>>();
        requests.add(result);
        provider.index(id, record, result::complete);
    }

    private static void waitForIndexing(List<CompletableFuture<AsyncResult<Void>>> requests) throws Exception {
        for (var request : requests) {
            AsyncResult<Void> result = request.get(25, TimeUnit.SECONDS);
            assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
        }
    }

    private static String requiredEnvironment(String key) {
        String value = System.getenv(key);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + key);
        return value;
    }

    private static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var future = new CompletableFuture<AsyncResult<T>>();
        operation.accept(future::complete);
        return future.get(32, TimeUnit.SECONDS);
    }

    private static void done(Consumer<Handler<AsyncResult<Void>>> operation) throws Exception {
        success(operation);
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        AsyncResult<T> result = await(operation);
        if (result.failed()) throw new AssertionError("Elasticsearch provider operation failed", result.cause());
        return result.result();
    }
}
