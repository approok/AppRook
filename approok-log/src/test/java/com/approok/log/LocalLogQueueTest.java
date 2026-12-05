package com.approok.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.approok.cache.SystemCache;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.Log;
import com.approok.core.log.Logger;
import com.approok.core.type.CacheEventType;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.web.config.HttpServerConfig;
import org.junit.jupiter.api.Test;

class LocalLogQueueTest {
    @Test
    void keepsTheTwoNewestRecordsAndCountsEachEviction() throws Exception {
        var settings = new LoggerConfig().setCachedLogCount(2).setPushBatchSize(10);
        try (var service = new LocalService(settings); var client = HttpClient.newHttpClient()) {
            service.deploy();
            var app = service.application;
            var producer = service.producer;
            var allLogs = service.uri("allLogs?cached=true");
            var cache = app.caching().<Object, JsonObject>queueCache(SystemCache.CACHE_LOG + settings.getAnnounceAddress());
            var events = new ArrayList<CacheEvent>();
            cache.addEntryUpdateListeners((type, key, oldValue, newValue) -> events.add(new CacheEvent(type, key)));

            producer.info("first");
            producer.info("second");
            assertEquals(Set.of("first", "second"), cachedMessages(client, allLogs, 2));
            assertEquals(0, app.getLocalLogQueueDroppedCount());

            producer.info("third");
            assertEquals(Set.of("second", "third"), cachedMessages(client, allLogs, 2));
            assertEquals(1, app.getLocalLogQueueDroppedCount());

            producer.info("fourth");
            assertEquals(Set.of("third", "fourth"), cachedMessages(client, allLogs, 2));
            assertEquals(2, app.getLocalLogQueueDroppedCount());

            assertEquals(List.of(CacheEventType.CREATED, CacheEventType.CREATED, CacheEventType.REMOVED,
                    CacheEventType.CREATED, CacheEventType.REMOVED, CacheEventType.CREATED),
                    events.stream().map(CacheEvent::type).toList());
            assertEquals(events.get(0).key(), events.get(2).key());
            assertEquals(events.get(1).key(), events.get(4).key());
            assertEquals(Set.of(events.get(3).key(), events.get(5).key()), cache.store().keySet());
        }
    }

    private record CacheEvent(CacheEventType type, Object key) {}

    @Test
    void eventBusAndHttpKeepMakingProgressAtDefaultCapacity() throws Exception {
        var settings = new LoggerConfig();
        int capacity = Math.toIntExact(LoggerConfig.DEFAULT_LOGGER_CACHED_LOG_COUNT);
        int eventBusRecords = 256;
        try (var service = new LocalService(settings); var client = HttpClient.newHttpClient()) {
            service.deploy();
            for (int index = 0; index < capacity; index++) {
                service.producer.info("seed-" + index);
            }
            assertEquals(0, service.application.getLocalLogQueueDroppedCount());

            var request = HttpRequest.newBuilder(service.uri("addLog")).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JsonArray()
                            .add(new Log(LogLevel.INFO, "from-http").toJson()).encode()))
                    .build();
            var httpCompleted = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            for (int index = 0; index < eventBusRecords; index++) {
                String message = "from-eventbus-" + index;
                service.application.runOnContext(ignored -> service.producer.info(message));
            }
            var eventBusCompleted = new CompletableFuture<Void>();
            service.application.runOnContext(ignored -> eventBusCompleted.complete(null));

            CompletableFuture.allOf(httpCompleted, eventBusCompleted).get(7, TimeUnit.SECONDS);
            assertEquals(200, httpCompleted.join().statusCode(), httpCompleted.join().body());

            int evicted = eventBusRecords + 1;
            assertEquals(evicted, service.application.getLocalLogQueueDroppedCount());
            var messages = cachedMessages(client, service.uri("allLogs?cached=true&page=" + capacity), capacity);
            assertEquals(capacity, messages.size());
            assertTrue(messages.contains("from-http"));
            for (int index = 0; index < eventBusRecords; index++) {
                assertTrue(messages.contains("from-eventbus-" + index));
            }
            for (int index = 0; index < evicted; index++) {
                assertFalse(messages.contains("seed-" + index));
            }
            assertTrue(messages.contains("seed-" + evicted));
        }
    }

    private static Set<String> cachedMessages(HttpClient client, URI uri, int expectedSize) throws Exception {
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        var records = new JsonArray(response.body());
        assertEquals(expectedSize, records.size());
        Set<String> messages = new HashSet<>();
        for (int index = 0; index < records.size(); index++) {
            JsonObject record = records.getJsonObject(index);
            messages.add(record.getString("message"));
        }
        return messages;
    }

    private static final class LocalService implements AutoCloseable {
        private final LoggerApplication application;
        private final Logger producer;
        private final HttpServerConfig endpoint;

        LocalService(LoggerConfig settings) {
            var runtime = AppRookConfig.defaultConfig();
            runtime.setContextThreadCount(1);
            runtime.setWorkerThreadCount(1);
            application = new LoggerApplication("local-log-queue-test", runtime);
            application.setClusterConfig(new ClusterConfig("local"));
            application.setClustered(false);
            endpoint = new HttpServerConfig().setHost("127.0.0.1").setPort(0).setRootPath("/log");
            application.setEndPointConfig(endpoint);
            application.setLoggerConfig(settings);
            var output = new EventBusLogOutputConfig(settings.getAnnounceAddress());
            producer = Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(application, output));
        }

        void deploy() throws Exception {
            LocalLogQueueTest.<AppRookApplication>await(application::deploy);
        }

        URI uri(String path) {
            return URI.create("http://127.0.0.1:" + endpoint.getPort() + "/log/" + path);
        }

        @Override
        public void close() throws Exception {
            try {
                if (application.webServer() != null && application.webServer().isListening()) {
                    LocalLogQueueTest.<Void>await(application.webServer().stopGracefully()::onComplete);
                }
                LocalLogQueueTest.<Void>await(application::stopApplication);
            } finally {
                var context = application.getContextEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
                var worker = application.getWorkerEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
                context.get(5, TimeUnit.SECONDS);
                worker.get(5, TimeUnit.SECONDS);
            }
        }
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        var completion = new CompletableFuture<T>();
        start.accept(result -> {
            if (result.succeeded()) {
                completion.complete(result.result());
            } else {
                completion.completeExceptionally(result.cause());
            }
        });
        return completion.get(5, TimeUnit.SECONDS);
    }
}
