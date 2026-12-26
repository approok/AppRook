package com.approok.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

import com.approok.cache.QueueCache;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.core.log.EventBusLogOutputProvider;
import com.approok.core.log.Log;
import com.approok.core.log.Logger;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.AcknowledgingLogStoreProvider;
import com.approok.log.store.LogStoreProvider;
import com.approok.provider.core.DataSourceProvider;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.discoveryV2.HttpDiscoveryV2;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LoggerSourceQueryTest {
    private static final String HOST = "127.0.0.1";

    @Test
    void matchesLogsFromTwoApplicationsAndSkipsRecordsWithNoSource() throws Exception {
        var ports = Ports.allocate();
        var clusterName = "logger-source-" + UUID.randomUUID();
        var collector = new LoggerApplication("source-collector", runtimeConfig());
        var invoice = new EventBusApplication("invoice-importer", runtimeConfig());
        var stock = new EventBusApplication("stock-worker", runtimeConfig());
        var logging = new LoggerConfig();
        var http = HttpServerConfig.of(HOST, 0, "/log");
        http.setWorkerThreads(1);
        var discovery = new HttpDiscoveryServerConfig().setHost(HOST).setPort(ports.discovery())
                .setRootPath(http.getRootPath());
        discovery.setWorkerThreads(1);
        String discoveryUrl = "http://" + HOST + ":" + ports.discovery() + discovery.getRootPath() + "/";

        try (AutoCloseable stopCollector = () -> closeCollector(collector);
                AutoCloseable stopInvoice = () -> stop(invoice);
                AutoCloseable stopStock = () -> stop(stock);
                var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            collector.setLoggerConfig(logging);
            collector.setEndPointConfig(http);
            join(collector, clusterName, ports.collector(), new DiscoveryConfig().setHttpDiscoveryServerConfig(discovery));
            join(invoice, clusterName, ports.invoice(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            join(stock, clusterName, ports.stock(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));

            Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(invoice,
                    new EventBusLogOutputConfig(logging.getAnnounceAddress()))).info("invoice imported");
            Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(stock,
                    new EventBusLogOutputConfig(logging.getAnnounceAddress()))).info("stock updated");

            String url = "http://" + HOST + ":" + http.getPort() + "/log";
            var legacy = new Log(LogLevel.INFO, "legacy record");
            var standalone = new Log(LogLevel.INFO, "standalone record");
            standalone.setSourceName("standalone-client");
            var request = HttpRequest.newBuilder(URI.create(url + "/addLog")).timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JsonArray().add(legacy.toJson())
                            .add(standalone.toJson()).encode()))
                    .build();
            assertEquals(200, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            awaitRecords(client, url, 4);
            var unlabelled = query(client, url, "?content=legacy");
            assertEquals(1, unlabelled.size());
            assertFalse(unlabelled.getJsonObject(0).containsKey("sourceName"));

            assertSource(query(client, url, "?source=invoice"), "invoice-importer", "invoice imported");
            assertSource(query(client, url, "?source=stock-worker"), "stock-worker", "stock updated");
            var byNameOnly = query(client, url, "?source=standalone-client");
            assertEquals(1, byNameOnly.size());
            assertEquals("standalone-client", byNameOnly.getJsonObject(0).getString("sourceName"));
            assertFalse(byNameOnly.getJsonObject(0).containsKey("sourceHost"));
            var byHost = query(client, url, "?source=127.0.0.1");
            assertEquals(2, byHost.size());
            assertEquals(Set.of("invoice-importer", "stock-worker"),
                    Set.of(byHost.getJsonObject(0).getString("sourceName"), byHost.getJsonObject(1).getString("sourceName")));
            assertEquals(0, query(client, url, "?source=unknown").size());
        }
    }

    private static void assertSource(JsonArray matches, String sourceName, String message) {
        assertEquals(1, matches.size());
        var record = matches.getJsonObject(0);
        assertEquals(sourceName, record.getString("sourceName"));
        assertEquals(HOST, record.getString("sourceHost"));
        assertEquals(message, record.getString("message"));
    }

    @Test
    void twoProducersKeepDeliveringDuringAnAmbiguousStoreFailure() throws Exception {
        var ports = Ports.allocate();
        var name = "logger-persistence-" + UUID.randomUUID();
        var collector = new LoggerApplication("persistent-collector", runtimeConfig());
        var invoice = new EventBusApplication("invoice-importer", runtimeConfig());
        var stock = new EventBusApplication("stock-worker", runtimeConfig());
        var settings = new LoggerConfig().setCachedLogCount(2).setPushBatchSize(2);
        var store = new OutageStore(settings);
        var http = HttpServerConfig.of(HOST, 0, "/log");
        http.setWorkerThreads(1);
        var discovery = new HttpDiscoveryServerConfig().setHost(HOST).setPort(ports.discovery())
                .setRootPath(http.getRootPath());
        discovery.setWorkerThreads(1);
        String discoveryUrl = "http://" + HOST + ":" + ports.discovery() + discovery.getRootPath() + "/";

        try (AutoCloseable stopCollector = () -> closeCollector(collector);
                AutoCloseable stopInvoice = () -> stop(invoice);
                AutoCloseable stopStock = () -> stop(stock);
                var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            collector.setLoggerConfig(settings);
            collector.setEndPointConfig(http);
            collector.setLoggerApplicationSpi(new StoreSpi(handler -> handler.handle(Future.succeededFuture(store))));
            join(collector, name, ports.collector(), new DiscoveryConfig().setHttpDiscoveryServerConfig(discovery));
            join(invoice, name, ports.invoice(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            join(stock, name, ports.stock(), new DiscoveryConfig().setDiscoveryServerAddress(discoveryUrl));
            String url = "http://" + HOST + ":" + http.getPort() + "/log";

            Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(invoice,
                    new EventBusLogOutputConfig(settings.getAnnounceAddress()))).info("invoice imported");
            var lostReply = store.firstReply.get(5, TimeUnit.SECONDS);
            Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(stock,
                    new EventBusLogOutputConfig(settings.getAnnounceAddress()))).info("stock updated");
            awaitCondition(() -> collector.getLogPersistenceStats().pending() == 2);

            var request = HttpRequest.newBuilder(URI.create(url + "/addLog")).timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JsonArray()
                            .add(new Log(LogLevel.INFO, "overflow during outage").toJson()).encode()))
                    .build();
            assertEquals(200, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            assertSource(query(client, url, "?cached=true&source=stock-worker"), "stock-worker", "stock updated");
            assertEquals(1, collector.getLocalLogQueueDroppedCount());
            assertEquals(1, collector.getLogPersistenceStats().dropped());

            lostReply.handle(Future.failedFuture("connection lost after writing"));
            awaitCondition(() -> collector.getLogPersistenceStats().pending() == 0);
            assertEquals(new LoggerApplication.LogPersistenceStats(2, 1, 1, 1, 0),
                    collector.getLogPersistenceStats());
            assertEquals(2, store.documents.size());
            assertEquals(Set.of("invoice-importer", "stock-worker"), Set.copyOf(store.documents.values()));
        }
    }

    private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(20);
        assertTrue(condition.getAsBoolean());
    }

    @Test
    void replacingAReceiverRetiresItsSubscriptionsAndDrainsBothWritersOnStop() throws Exception {
        var existingWriters = storeWriters();
        var settings = new LoggerConfig().setAnnounceAddress("receiver-replacement").setPushBatchSize(1);
        var first = new OutageStore(settings);
        var second = new OutageStore(settings);
        var app = standaloneLogger(settings, new StoreSpi(handler -> handler.handle(Future.succeededFuture(first))));
        try (AutoCloseable cleanup = () -> stopStandalone(app)) {
            LoggerSourceQueryTest.<AppRookApplication>await(app::deploy);
            var logger = Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(app,
                    new EventBusLogOutputConfig(settings.getAnnounceAddress())));
            var previous = app.getLogReceiver();
            logger.info("old accepted batch");
            var firstReply = first.firstReply.get(4, TimeUnit.SECONDS);

            var current = new LogReceiver(app, second, settings.getAnnounceAddress(), 10, 1);
            app.setLogReceiver(current);
            String topic = settings.getAnnounceAddress() + "-" + LogLevel.INFO.toString().toLowerCase();
            assertEquals(1, app.eventBus().getLocalConsumers().keySet().stream()
                    .filter(registration -> topic.equals(registration.getTopic())).count());
            var ignored = new Log(LogLevel.INFO, "no longer admitted");
            ignored.setSourceName("closed-receiver");
            previous.insertLog(ignored);
            logger.info("new accepted batch");
            var secondReply = second.firstReply.get(4, TimeUnit.SECONDS);
            var writers = storeWriters();
            writers.removeAll(existingWriters);
            assertEquals(2, writers.size());

            var stopped = new CompletableFuture<AsyncResult<Void>>();
            app.stopApplication(stopped::complete);
            assertFalse(app.eventBus().getLocalConsumers().containTopic(topic));
            secondReply.handle(Future.succeededFuture(List.of(AcknowledgingLogStoreProvider.Outcome.STORED)));
            assertFalse(stopped.isDone());
            firstReply.handle(Future.succeededFuture(List.of(AcknowledgingLogStoreProvider.Outcome.STORED)));
            assertTrue(stopped.get(6, TimeUnit.SECONDS).succeeded());
            assertEquals(new LoggerApplication.LogPersistenceStats(1, 0, 0, 0, 0), previous.persistenceStats());
            assertEquals(new LoggerApplication.LogPersistenceStats(1, 0, 0, 0, 0), current.persistenceStats());
            awaitCondition(() -> writers.stream().noneMatch(Thread::isAlive));
        }
    }

    private static Set<Thread> storeWriters() {
        var writers = new HashSet<Thread>();
        for (var thread : Thread.getAllStackTraces().keySet()) {
            if (thread.getName().equals("approok-log-store")) writers.add(thread);
        }
        return writers;
    }

    @Test
    void theSameLoggerCanRedeployAndAcceptHttpAndEventBusWrites() throws Exception {
        var config = new LoggerConfig().setAnnounceAddress("same-instance").setPushBatchSize(1);
        var activeStore = new AtomicReference<>(new OutageStore(config));
        var app = standaloneLogger(config, new StoreSpi(handler -> handler.handle(Future.succeededFuture(activeStore.get()))));
        try (AutoCloseable cleanup = () -> stopStandalone(app);
                var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build()) {
            LoggerSourceQueryTest.<AppRookApplication>await(app::deploy);
            var previous = app.getLogReceiver();
            LoggerSourceQueryTest.<Void>await(app::stopApplication);

            var newStore = new OutageStore(config);
            activeStore.set(newStore);
            app.setEndPointConfig(standaloneEndpoint());
            LoggerSourceQueryTest.<AppRookApplication>await(app::deploy);
            assertNotNull(app.getLogReceiver());
            assertNotSame(previous, app.getLogReceiver());
            var url = "http://" + HOST + ":" + app.getEndPointConfig().getPort() + "/log";
            var webLog = new Log(LogLevel.INFO, "http-after-restart");
            webLog.setSourceName("http-client");
            var request = HttpRequest.newBuilder(URI.create(url + "/addLog")).timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(new JsonArray().add(webLog.toJson()).encode()))
                    .build();
            assertEquals(200, client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode());
            newStore.firstReply.get(4, TimeUnit.SECONDS)
                    .handle(Future.succeededFuture(List.of(AcknowledgingLogStoreProvider.Outcome.STORED)));

            Logger.create().addLogOutputProvider(new EventBusLogOutputProvider(app,
                    new EventBusLogOutputConfig(config.getAnnounceAddress()))).info("event-bus-after-restart");
            awaitCondition(() -> app.getLogPersistenceStats().stored() == 2);
            assertEquals(2, query(client, url, "?cached=true").size());
            assertEquals(Set.of("http-client", app.getName()), Set.copyOf(newStore.documents.values()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void anEarlierDeploysStoreCallbackCannotActivateAReceiverInTheNewDeploy(boolean builtIn) throws Exception {
        var config = new LoggerConfig().setAnnounceAddress("old-deployment");
        var waiting = new LinkedBlockingQueue<Runnable>();
        var app = new LoggerApplication("standalone-persistence", runtimeConfig()) {
            @Override public void initDataProvider(WiApplication application, Handler<AsyncResult<DataSourceProvider>> handler) {
                setStoreProvider(new OutageStore(config));
                waiting.add(() -> handler.handle(Future.succeededFuture(null)));
            }
        };
        if (builtIn) config.setDataProviderConnectionOptions(new MongoDbConnectionOptions());
        configureStandalone(app, config, new StoreSpi(handler -> {
            var store = new OutageStore(config);
            waiting.add(() -> handler.handle(Future.succeededFuture(store)));
        }));
        try (AutoCloseable cleanup = () -> stopStandalone(app)) {
            LoggerSourceQueryTest.<AppRookApplication>await(app::deploy);
            var previous = waiting.poll(4, TimeUnit.SECONDS);
            assertNotNull(previous);
            LoggerSourceQueryTest.<Void>await(app::stopApplication);

            app.setEndPointConfig(standaloneEndpoint());
            LoggerSourceQueryTest.<AppRookApplication>await(app::deploy);
            var current = waiting.poll(4, TimeUnit.SECONDS);
            assertNotNull(current);
            previous.run();
            assertNull(app.getLogReceiver());
            assertFalse(app.eventBus().getLocalConsumers().containTopic(config.getAnnounceAddress() + "-info"));
            current.run();
            assertNotNull(app.getLogReceiver());
        }
    }

    @Test
    void delayedStoreStartupCannotRegisterAReceiverAfterStop() throws Exception {
        var settings = new LoggerConfig().setAnnounceAddress("late-receiver");
        var delayed = new CompletableFuture<Handler<AsyncResult<LogStoreProvider>>>();
        var app = standaloneLogger(settings, new StoreSpi(delayed::complete));
        try (AutoCloseable cleanup = () -> stopStandalone(app)) {
            LoggerSourceQueryTest.<AppRookApplication>await(app::deploy);
            var completion = delayed.get(4, TimeUnit.SECONDS);
            LoggerSourceQueryTest.<Void>await(app::stopApplication);
            var store = new OutageStore(settings);
            completion.handle(Future.succeededFuture(store));

            assertNull(app.getLogReceiver());
            assertFalse(app.eventBus().getLocalConsumers().containTopic(settings.getAnnounceAddress() + "-info"));
            assertFalse(store.firstReply.isDone());
        }
    }

    private static LoggerApplication standaloneLogger(LoggerConfig config, LoggerApplicationSpi spi) {
        var app = new LoggerApplication("standalone-persistence", runtimeConfig());
        configureStandalone(app, config, spi);
        return app;
    }

    private static void configureStandalone(LoggerApplication app, LoggerConfig config, LoggerApplicationSpi spi) {
        app.setClusterConfig(new ClusterConfig("local"));
        app.setClustered(false);
        app.setEndPointConfig(standaloneEndpoint());
        app.setLoggerConfig(config);
        app.setLoggerApplicationSpi(spi);
    }

    private static HttpServerConfig standaloneEndpoint() {
        return new HttpServerConfig().setHost(HOST).setPort(0).setRootPath("/log");
    }

    private static void stopStandalone(LoggerApplication app) throws Exception {
        try {
            if (app.webServer() != null && app.webServer().isListening()) {
                LoggerSourceQueryTest.<Void>await(app::stopApplication);
            }
        } finally {
            stop(app);
        }
    }

    private record StoreSpi(Consumer<Handler<AsyncResult<LogStoreProvider>>> initialise) implements LoggerApplicationSpi {
        @Override public void dataProviderInitialized(DataSourceProvider data) {}
        @Override public void dataProviderInitializingException(Throwable cause) {}
        @Override public void logCaught(Log log, Handler<Boolean> handler) { handler.handle(true); }
        @Override public void beforePushLogs(QueueCache<JsonObject> cache, Handler<Boolean> handler) {
            handler.handle(true);
        }
        @Override public void initLogStoreProvider(Handler<AsyncResult<LogStoreProvider>> handler) {
            initialise.accept(handler);
        }
    }

    private record OutageStore(LoggerConfig getLoggerConfig, ConcurrentHashMap<String, String> documents,
            CompletableFuture<Handler<AsyncResult<List<Outcome>>>> firstReply) implements AcknowledgingLogStoreProvider {
        OutageStore(LoggerConfig config) {
            this(config, new ConcurrentHashMap<>(), new CompletableFuture<>());
        }

        @Override public void writeBatch(List<Write> records, Handler<AsyncResult<List<Outcome>>> handler) {
            records.forEach(record -> documents.putIfAbsent(record.id(), record.document().getString("sourceName")));
            if (!firstReply.complete(handler)) {
                handler.handle(Future.succeededFuture(records.stream().map(record -> Outcome.STORED).toList()));
            }
        }

        @Override public void initConnection(Handler<AsyncResult<DataSourceProvider>> handler) {
            handler.handle(Future.succeededFuture(null));
        }

        @Override public void fetchLogs(List<LogLevel> levels, String trackingId, String source, String content,
                List<Long> dates, int size, Handler<AsyncResult<JsonArray>> handler) {
            handler.handle(Future.succeededFuture(new JsonArray()));
        }

        @Override public void insertLogs(JsonArray logs) {
            throw new AssertionError("Expected acknowledged writes");
        }
    }

    private static void awaitRecords(HttpClient client, String url, int count) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        var records = query(client, url, "");
        while (records.size() < count && System.nanoTime() < deadline) {
            Thread.sleep(25);
            records = query(client, url, "");
        }
        assertEquals(count, records.size(), records::encode);
    }

    private static JsonArray query(HttpClient client, String url, String parameters) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url + "/allLogs" + parameters))
                .timeout(Duration.ofSeconds(3)).build();
        var response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return new JsonArray(response.body());
    }

    private static AppRookConfig runtimeConfig() {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return config;
    }

    private static void join(AppRookApplication app, String name, int port, DiscoveryConfig discovery) throws Exception {
        app.getAppRookConfig().setSecurityProfile(com.approok.core.app.SecurityProfile.DEVELOPMENT);
        app.setClusterConfig(new ClusterConfig(name)
                .setDiscoverySpiConfig(discovery.setDiscoveryType(DiscoveryType.HTTP))
                .setCommunicationSpiConfig(new CommunicationSpiConfig(SocketAddress.inetSocketAddress(port, HOST))));
        LoggerSourceQueryTest.<AppRookApplication>await(app::deploy);
    }

    private static void closeCollector(LoggerApplication collector) throws Exception {
        try {
            if (collector.webServer() != null && collector.webServer().isListening()) {
                LoggerSourceQueryTest.<Void>await(collector.webServer().stopGracefully()::onComplete);
            }
        } finally {
            stop(collector);
        }
    }

    private static void stop(AppRookApplication app) throws Exception {
        try {
            if (app.cluster() != null) {
                try {
                    if (app.cluster().getDiscoverySpi() instanceof HttpDiscoveryV2 discovery
                            && discovery.getHttpServer() != null) {
                        LoggerSourceQueryTest.<Void>await(discovery.getHttpServer().stopGracefully()::onComplete);
                    }
                } finally {
                    LoggerSourceQueryTest.<Void>await(app::stopApplication);
                }
            }
        } finally {
            var context = app.getContextEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
            var worker = app.getWorkerEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
            context.get(5, TimeUnit.SECONDS);
            worker.get(5, TimeUnit.SECONDS);
        }
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var outcome = new CompletableFuture<T>();
        operation.accept(result -> {
            if (result.succeeded()) outcome.complete(result.result());
            else outcome.completeExceptionally(result.cause());
        });
        return outcome.get(10, TimeUnit.SECONDS);
    }

    private record Ports(int discovery, int collector, int invoice, int stock) {
        static Ports allocate() throws Exception {
            var loopback = InetAddress.getByName(HOST);
            try (var discovery = new ServerSocket(0, 1, loopback);
                    var collector = new ServerSocket(0, 1, loopback);
                    var invoice = new ServerSocket(0, 1, loopback);
                    var stock = new ServerSocket(0, 1, loopback)) {
                return new Ports(discovery.getLocalPort(), collector.getLocalPort(), invoice.getLocalPort(), stock.getLocalPort());
            }
        }
    }
}
