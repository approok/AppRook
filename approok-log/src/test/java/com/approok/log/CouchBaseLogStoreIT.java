package com.approok.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetSocketAddress;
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
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import com.approok.cache.QueueCache;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.async.Promise;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.CouchBaseLogStoreProvider;
import com.approok.log.store.LogStoreProvider;
import com.approok.log.store.AcknowledgingLogStoreProvider.Outcome;
import com.approok.log.store.AcknowledgingLogStoreProvider.Write;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.DataSourceProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.couchbase.CouchBaseConenctionPool;
import com.approok.provider.couchbase.CouchBaseConnectionOptions;
import com.approok.provider.couchbase.CouchBaseProvider;
import com.approok.web.config.HttpServerConfig;
import com.couchbase.client.core.cnc.Event;
import com.couchbase.client.core.cnc.SimpleEventBus;
import com.couchbase.client.core.cnc.events.core.ShutdownCompletedEvent;
import com.couchbase.client.core.cnc.events.core.ShutdownInitiatedEvent;
import com.couchbase.client.core.env.NetworkResolution;
import com.couchbase.client.core.error.CouchbaseException;
import com.couchbase.client.core.service.ServiceType;
import com.couchbase.client.java.Cluster;
import com.couchbase.client.java.Collection;
import com.couchbase.client.java.diagnostics.WaitUntilReadyOptions;
import com.couchbase.client.java.env.ClusterEnvironment;
import com.couchbase.client.java.query.QueryOptions;
import com.couchbase.client.java.query.QueryScanConsistency;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import com.sun.net.httpserver.HttpServer;

/** Opt-in integration tests for a dedicated Couchbase node forwarded to loopback. */
@Timeout(30)
@Execution(ExecutionMode.SAME_THREAD)
class CouchBaseLogStoreIT {
    private static final String HOST = "127.0.0.1";
    private static final String BUCKET = "approok-logs-it";
    private static final Duration CONNECTION_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration QUERY_TIMEOUT = Duration.ofSeconds(3);
    private static final int PENDING_READ_LIMIT = 32;
    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();
    private static int kvPort;
    private static int managerPort;
    private static int queryPort;
    private static String user;
    private static String password;

    @BeforeAll
    static void configure() {
        kvPort = Integer.parseInt(requiredEnvironment("APPROOK_IT_COUCHBASE_KV_PORT"));
        managerPort = Integer.parseInt(requiredEnvironment("APPROOK_IT_COUCHBASE_MANAGER_PORT"));
        queryPort = Integer.parseInt(requiredEnvironment("APPROOK_IT_COUCHBASE_QUERY_PORT"));
        user = requiredEnvironment("APPROOK_IT_COUCHBASE_USER");
        password = requiredEnvironment("APPROOK_IT_COUCHBASE_PASSWORD");
    }

    @Test
    void builderAcquiresAUsableClusterAndBucket() throws Exception {
        var environment = environment();
        var pool = new CouchBaseConenctionPool().setConnectionOptions(options(environment, password));
        CouchBaseProvider provider = build(pool);
        Cluster cluster = success(provider::getConnection);
        try {
            assertSame(pool, provider.getConnectionPool());
            assertSame(cluster, CouchBaseLogStoreIT.<Cluster>success(provider::getConnection));
            Collection collection = success(handler -> provider.getDefaultCollection(BUCKET, handler));
            cluster.bucket(BUCKET).waitUntilReady(Duration.ofSeconds(10),
                    WaitUntilReadyOptions.waitUntilReadyOptions().serviceTypes(ServiceType.KV));
            String key = UUID.randomUUID().toString();
            var record = com.couchbase.client.java.json.JsonObject.create().put("message", "builder round trip");
            collection.insert(key, record);
            try {
                assertEquals("builder round trip", collection.get(key).contentAsObject().getString("message"));
                collection.replace(key, record.put("message", "updated"));
                assertEquals("updated", collection.get(key).contentAsObject().getString("message"));
            } finally {
                collection.remove(key);
            }
            assertFalse(collection.exists(key).exists());
        } finally {
            provider.releaseConnection(cluster);
            environment.shutdown();
        }
    }

    @Test
    void releasingTheClusterAllowsLiveReacquisition() throws Exception {
        var environment = environment();
        try {
            var pool = new CouchBaseConenctionPool().setConnectionOptions(options(environment, password));
            CouchBaseProvider provider = build(pool);
            Cluster first = success(provider::getConnection);
            assertEquals(List.of(1), first.query("SELECT RAW 1").rowsAs(Integer.class));
            provider.releaseConnection(first);
            assertThrows(CouchbaseException.class, () -> first.query("SELECT RAW 1"));
            Cluster second = success(provider::getConnection);
            try {
                assertNotSame(first, second);
                assertEquals(List.of(1), second.query("SELECT RAW 1").rowsAs(Integer.class));
            } finally {
                provider.releaseConnection(second);
            }
        } finally {
            environment.shutdown();
        }
    }

    @Test
    void builderCanUseTheSdkOwnedEnvironment() throws Exception {
        var settings = options(null, password);
        settings.setHosts(null);
        settings.setHost("couchbase://" + HOST + ":" + kvPort + "?io.networkResolution=external");
        var provider = build(new CouchBaseConenctionPool().setConnectionOptions(settings));
        Cluster cluster = success(provider::getConnection);
        try {
            assertEquals(List.of(1), cluster.query("SELECT RAW 1").rowsAs(Integer.class));
        } finally {
            provider.releaseConnection(cluster);
        }
    }

    @Test
    void acquisitionDeliversSynchronousDriverFailure() throws Exception {
        var environment = environment();
        try {
            var settings = options(environment, password);
            settings.setHosts(null);
            settings.setHost("couchbase://127.0.0.1:invalid");
            var pool = new CouchBaseConenctionPool();
            pool.setConnectionOptions(settings);
            var result = CouchBaseLogStoreIT.<Cluster>await(pool::getConnection);
            assertTrue(result.failed());
            assertNotNull(result.cause());
        } finally {
            environment.shutdown();
        }
    }

    @Test
    void loggerPersistsABatchAndReadsFilteredLogsFromAHyphenatedBucket() throws Exception {
        try (var fixture = new LoggerFixture(password)) {
            fixture.deploy();
            var store = fixture.store();
            String tracking = UUID.randomUUID().toString();
            var queued = new CompletableFuture<Void>();
            fixture.application.runOnContext(ignored -> {
                var receiver = fixture.application.getLogReceiver();
                receiver.insertLog(log("older match", LogLevel.INFO, tracking, 2000));
                receiver.insertLog(log("newer match", LogLevel.INFO, tracking, 3000));
                receiver.insertLog(log("wrong level match", LogLevel.WARNING, tracking, 2500));
                receiver.insertLog(log("outside range match", LogLevel.INFO, tracking, 1000));
                queued.complete(null);
            });
            queued.get(5, TimeUnit.SECONDS);

            var readers = QueryOptions.queryOptions().scanConsistency(QueryScanConsistency.REQUEST_PLUS)
                    .parameters(com.couchbase.client.java.json.JsonObject.create().put("tracking", tracking));
            String count = "SELECT RAW COUNT(*) FROM " + quotedBucket() + " WHERE trackingId = $tracking";
            int stored = 0;
            for (int attempt = 0; attempt < 16 && stored < 4; attempt++) {
                stored = store.getDataSource().query(count, readers).rowsAs(Integer.class).getFirst();
                if (stored < 4) Thread.sleep(150);
            }
            assertEquals(4, stored);
            JsonArray rows = success(handler -> store.fetchLogs(List.of(LogLevel.INFO), tracking, null, "match",
                    List.of(2000L, 3000L), 10, handler));
            assertEquals(List.of("newer match", "older match"),
                    rows.streamAsJsonObject().map(row -> row.getString("message")).toList());
            assertNotNull(rows.getJsonObject(0).getString("date"));
            JsonArray limited = success(handler -> store.fetchLogs(List.of(LogLevel.INFO), tracking, null, "match",
                    List.of(2000L, 3000L), 1, handler));
            assertEquals(1, limited.size());
            assertEquals("newer match", limited.getJsonObject(0).getString("message"));
        }
    }

    @Test
    void acknowledgedReplayKeepsOneDocumentAndReportsPartialRejection() throws Exception {
        try (var fixture = new LoggerFixture(password)) {
            fixture.deploy();
            var store = fixture.store();
            var options = (CouchBaseConnectionOptions) store.getLoggerConfig().getDataProviderConnectionOptions();
            var collection = store.getDataSource().bucket(options.getBucketName()).defaultCollection();
            String tracking = "replay-" + UUID.randomUUID();
            var entry = new Write(tracking, log("once", LogLevel.INFO, tracking, 2000).toJson());
            var rejected = new Write("invalid-" + tracking, null);

            assertEquals(List.of(Outcome.REJECTED, Outcome.STORED),
                    CouchBaseLogStoreIT.<List<Outcome>>success(handler -> store.writeBatch(List.of(rejected, entry), handler)));
            var changed = new Write(tracking, log("must not replace", LogLevel.INFO, tracking, 2000).toJson());
            assertEquals(List.of(Outcome.STORED),
                    CouchBaseLogStoreIT.<List<Outcome>>success(handler -> store.writeBatch(List.of(changed), handler)));
            assertEquals("once", collection.get(tracking).contentAsObject().getString("message"));
        }
    }

    @Test
    void loggerReportsARealAuthenticationFailureWithoutPublishingTheStore() throws Exception {
        try (var fixture = new LoggerFixture(password + "wrong")) {
            fixture.start();
            AsyncResult<DataSourceProvider> result = fixture.ready.get(9, TimeUnit.SECONDS);
            assertTrue(result.failed());
            assertNotNull(result.cause());
            assertNull(fixture.store().getDataSource());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void delayedCouchbaseQueryDoesNotBlockTheLogContext(boolean write) throws Exception {
        String marker = "approok-hold-" + UUID.randomUUID();
        var received = new CountDownLatch(1);
        var respond = new CountDownLatch(1);
        HttpServer proxy = HttpServer.create(new InetSocketAddress(HOST, 0), 0);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            proxy.setExecutor(executor);
            proxy.createContext("/", exchange -> {
                try (exchange) {
                    byte[] requestBody = exchange.getRequestBody().readAllBytes();
                    if (new String(requestBody, StandardCharsets.UTF_8).contains(marker)) {
                        received.countDown();
                        if (!respond.await(5, TimeUnit.SECONDS)) throw new IOException("Test response was not released");
                    }
                    var request = HttpRequest.newBuilder(endpoint(queryPort, exchange.getRequestURI().toString()))
                            .timeout(Duration.ofSeconds(5))
                            .method(exchange.getRequestMethod(), HttpRequest.BodyPublishers.ofByteArray(requestBody));
                    for (String header : List.of("Content-Type", "Authorization")) {
                        String value = exchange.getRequestHeaders().getFirst(header);
                        if (value != null) request.header(header, value);
                    }
                    var response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                    response.headers().firstValue("Content-Type")
                            .ifPresent(value -> exchange.getResponseHeaders().set("Content-Type", value));
                    exchange.sendResponseHeaders(response.statusCode(), response.body().length);
                    exchange.getResponseBody().write(response.body());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            proxy.start();
            try {
                configureQueryPort(proxy.getAddress().getPort());
                try (var fixture = new LoggerFixture(password)) {
                    fixture.deploy();
                    var store = fixture.store();
                    var read = new CompletableFuture<AsyncResult<JsonArray>>();
                    var admitted = new ArrayList<CompletableFuture<AsyncResult<JsonArray>>>();
                    var overflowReplies = new AtomicInteger();
                    try {
                        if (write) {
                            store.insertLogs(new JsonArray().add(log(marker, LogLevel.INFO, marker, 2000).toJson()));
                        } else {
                            store.fetchLogs(null, marker, null, null, List.of(-1L, -1L), 10, result -> {
                                if (fixture.application.getContextEventLoopGroup().next().inEventLoop()) {
                                    read.complete(result);
                                } else {
                                    read.completeExceptionally(new AssertionError("Read callback must run on the context"));
                                }
                            });
                        }
                        assertTrue(received.await(2, TimeUnit.SECONDS), "The query must reach the live forwarding path");
                        var heartbeat = new CompletableFuture<Void>();
                        fixture.application.runOnContext(ignored -> heartbeat.complete(null));
                        heartbeat.get(1, TimeUnit.SECONDS);
                        if (!write) {
                            for (int i = 1; i < PENDING_READ_LIMIT; i++) {
                                var pending = new CompletableFuture<AsyncResult<JsonArray>>();
                                fetch(store, pending::complete);
                                admitted.add(pending);
                            }
                            var rejected = new CompletableFuture<AsyncResult<JsonArray>>();
                            fetch(store, result -> {
                                overflowReplies.incrementAndGet();
                                rejected.complete(result);
                            });
                            var overflow = rejected.get(1, TimeUnit.SECONDS);
                            assertTrue(overflow.failed());
                            assertInstanceOf(RejectedExecutionException.class, overflow.cause());
                            assertFalse(read.isDone(), "The active read must still be pending");
                        }
                    } finally {
                        respond.countDown();
                    }
                    if (write) {
                        var options = QueryOptions.queryOptions().scanConsistency(QueryScanConsistency.REQUEST_PLUS)
                                .parameters(com.couchbase.client.java.json.JsonObject.create().put("tracking", marker));
                        String count = "SELECT RAW COUNT(*) FROM " + quotedBucket() + " WHERE trackingId = $tracking";
                        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                        while (true) {
                            if (store.getDataSource().query(count, options).rowsAs(Integer.class).getFirst() == 1) break;
                            assertTrue(System.nanoTime() < deadline, "The delayed document must be stored");
                            Thread.sleep(50);
                        }
                    } else {
                        assertTrue(read.get(3, TimeUnit.SECONDS).succeeded());
                        for (var pending : admitted) assertTrue(pending.get(3, TimeUnit.SECONDS).succeeded());
                        assertTrue(CouchBaseLogStoreIT.<JsonArray>await(handler -> fetch(store, handler)).succeeded());
                        assertEquals(1, overflowReplies.get());
                    }
                }
            } finally {
                respond.countDown();
                proxy.stop(0);
                configureQueryPort(queryPort);
            }
        }
    }

    @ParameterizedTest
    @EnumSource
    void readSchedulingRejectionCompletesExactlyOnce(RejectedExecutor rejected) throws Exception {
        try (var fixture = new LoggerFixture(password)) {
            fixture.deploy();
            var rejection = new RejectedExecutionException("test context rejection");
            if (rejected == RejectedExecutor.WORKER) {
                fixture.application.getWorkerEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS)
                        .get(5, TimeUnit.SECONDS);
            } else {
                fixture.rejectFromWorkerOnly = rejected == RejectedExecutor.RESULT_CONTEXT;
                fixture.contextRejection = rejection;
            }
            var replies = new AtomicInteger();
            try {
                String workerRejection = null;
                for (int i = 0; i <= PENDING_READ_LIMIT; i++) {
                    var reply = CouchBaseLogStoreIT.<JsonArray>await(handler -> fetch(fixture.store(), result -> {
                        replies.incrementAndGet();
                        handler.handle(result);
                    }));
                    assertTrue(reply.failed());
                    assertInstanceOf(RejectedExecutionException.class, reply.cause());
                    if (rejected == RejectedExecutor.WORKER) {
                        if (i == 0) workerRejection = reply.cause().getMessage();
                        assertEquals(workerRejection, reply.cause().getMessage());
                    } else {
                        assertSame(rejection, reply.cause());
                    }
                    assertEquals(i + 1, replies.get());
                }
            } finally {
                fixture.contextRejection = null;
            }
        }
    }

    private enum RejectedExecutor { WORKER, DISPATCH_CONTEXT, RESULT_CONTEXT }

    private static void fetch(CouchBaseLogStoreProvider store, Handler<AsyncResult<JsonArray>> handler) {
        store.fetchLogs(null, null, null, null, List.of(-1L, -1L), 10, handler);
    }

    private static URI endpoint(int port, String path) {
        return URI.create("http://" + HOST + ":" + port + path);
    }

    private static void configureQueryPort(int port) throws Exception {
        String authorization = Base64.getEncoder().encodeToString((user + ":" + password).getBytes(StandardCharsets.UTF_8));
        String form = "hostname=" + HOST + "&kv=" + kvPort + "&mgmt=" + managerPort + "&n1ql=" + port;
        var request = HttpRequest.newBuilder(endpoint(managerPort, "/node/controller/setupAlternateAddresses/external"))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Basic " + authorization)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .PUT(HttpRequest.BodyPublishers.ofString(form)).build();
        assertEquals(2, HTTP.send(request, HttpResponse.BodyHandlers.discarding()).statusCode() / 100);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void shutdownDisposesTheOwnedClusterAndPreservesTheBaseResult(boolean baseFails) throws Exception {
        try (var fixture = new LoggerFixture(password)) {
            var provider = fixture.deploy();
            Cluster cluster = fixture.store().getDataSource();
            assertEquals(List.of(1), cluster.query("SELECT RAW 1").rowsAs(Integer.class));
            var failure = new IllegalStateException("test base shutdown failure");
            if (baseFails) fixture.stopFailure = failure;
            try {
                var result = CouchBaseLogStoreIT.<Void>await(fixture.application::stopApplication);
                if (baseFails) {
                    assertTrue(result.failed());
                    assertSame(failure, result.cause());
                } else {
                    assertTrue(result.succeeded());
                    fixture.stopped = true;
                }
                assertThrows(CouchbaseException.class, () -> cluster.query("SELECT RAW 1"));
                assertTrue(CouchBaseLogStoreIT.<Cluster>await(provider::getConnection).failed());
            } finally {
                fixture.stopFailure = null;
            }
        }
    }

    @Test
    void delayedSdkDisconnectLeavesTheContextRunningUntilShutdownCompletes() throws Exception {
        var disconnectEntered = new CountDownLatch(1);
        var allowDisconnect = new CountDownLatch(1);
        var disconnected = new AtomicBoolean();
        var events = new SimpleEventBus(true) {
            @Override public PublishResult publish(Event event) {
                if (event instanceof ShutdownInitiatedEvent) {
                    disconnectEntered.countDown();
                    try {
                        if (!allowDisconnect.await(6, TimeUnit.SECONDS)) {
                            throw new AssertionError("Test disconnect was not released");
                        }
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(interrupted);
                    }
                }
                if (event instanceof ShutdownCompletedEvent) disconnected.set(true);
                return super.publish(event);
            }
        };
        try (var fixture = new LoggerFixture(password, environmentBuilder().eventBus(events).build())) {
            fixture.deploy();
            Cluster cluster = fixture.store().getDataSource();
            assertEquals(List.of(1), cluster.query("SELECT RAW 1").rowsAs(Integer.class));
            var prepareStop = Promise.<Void>promise();
            var web = assertInstanceOf(com.approok.web.http.HttpServer.class, fixture.application.webServer());
            web.beforeStop(prepareStop::future);
            var first = new CompletableFuture<AsyncResult<Void>>();
            var second = new CompletableFuture<AsyncResult<Void>>();
            var firstReplies = new AtomicInteger();
            var secondReplies = new AtomicInteger();
            var original = new IllegalStateException("test HTTP stop preparation failure");
            fixture.application.runOnContext(ignored -> fixture.application.stopApplication(result -> {
                firstReplies.incrementAndGet();
                first.complete(result);
            }));
            fixture.application.runOnContext(ignored -> prepareStop.fail(original));
            try {
                assertTrue(disconnectEntered.await(3, TimeUnit.SECONDS));
                fixture.application.runOnContext(ignored -> fixture.application.stopApplication(result -> {
                    secondReplies.incrementAndGet();
                    second.complete(result);
                }));
                var heartbeat = new CompletableFuture<Void>();
                fixture.application.runOnContext(ignored -> heartbeat.complete(null));
                heartbeat.get(1, TimeUnit.SECONDS);
                assertFalse(first.isDone(), "The first stop must wait for SDK disconnect");
                assertFalse(second.isDone(), "A concurrent stop must also wait for SDK disconnect");
            } finally {
                allowDisconnect.countDown();
                web.beforeStop(Future::succeededFuture);
            }
            assertSame(original, first.get(5, TimeUnit.SECONDS).cause());
            assertSame(original, second.get(5, TimeUnit.SECONDS).cause());
            assertTrue(disconnected.get());
            assertEquals(1, firstReplies.get());
            assertEquals(1, secondReplies.get());
            assertThrows(CouchbaseException.class, () -> cluster.query("SELECT RAW 1"));
        }
    }

    private static CouchBaseProvider build(com.approok.provider.core.nosql.NoSQLConnectionPool<?> pool) throws Exception {
        return assertInstanceOf(CouchBaseProvider.class, success(DataSourceProviderBuilder.noSqlProvider()
                .setConnectionType(ConnectionType.CouchBase).setNoSQLConnectionPool(pool)::build));
    }

    private static String quotedBucket() {
        return Character.toString(96) + BUCKET + Character.toString(96);
    }

    private static String requiredEnvironment(String name) {
        String value = System.getenv(name);
        assertNotNull(value, "Set " + name + " for the dedicated Couchbase fixture");
        return value;
    }

    private static ClusterEnvironment environment() {
        return environmentBuilder().build();
    }

    private static ClusterEnvironment.Builder environmentBuilder() {
        return ClusterEnvironment.builder()
                .ioConfig(io -> io.networkResolution(NetworkResolution.EXTERNAL))
                .timeoutConfig(config -> config.connectTimeout(CONNECTION_TIMEOUT).queryTimeout(QUERY_TIMEOUT));
    }

    private static CouchBaseConnectionOptions options(ClusterEnvironment environment, String credential) {
        var options = new CouchBaseConnectionOptions();
        options.setHosts(List.of(HOST + ":" + kvPort + "/" + managerPort));
        options.setUser(user);
        options.setPassword(credential);
        options.setBucketName(BUCKET);
        options.setDatabase(BUCKET);
        options.setClusterEnvironment(environment);
        return options;
    }

    private static Log log(String message, LogLevel level, String tracking, long timestamp) {
        var record = new Log(level, message);
        record.setTrackingId(tracking);
        record.setInstant(Instant.ofEpochMilli(timestamp));
        return record;
    }

    private static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> call) throws Exception {
        var result = new CompletableFuture<AsyncResult<T>>();
        call.accept(result::complete);
        return result.get(9, TimeUnit.SECONDS);
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> call) throws Exception {
        var result = await(call);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
        return result.result();
    }

    private static final class LoggerFixture implements AutoCloseable {
        private final ClusterEnvironment environment;
        private final LoggerApplication application;
        private final CompletableFuture<AsyncResult<DataSourceProvider>> ready = new CompletableFuture<>();
        private boolean deployed;
        private boolean stopped;
        private volatile RuntimeException stopFailure;
        private volatile RejectedExecutionException contextRejection;
        private volatile boolean rejectFromWorkerOnly;

        private LoggerFixture(String credential) {
            this(credential, environment());
        }

        private LoggerFixture(String credential, ClusterEnvironment environment) {
            this.environment = environment;
            var configuration = AppRookConfig.defaultConfig();
            configuration.setContextThreadCount(1);
            configuration.setWorkerThreadCount(1);
            application = new LoggerApplication("couchbase-log-integration", configuration) {
                @Override public void runOnContext(Handler<Void> action) {
                    var rejection = contextRejection;
                    if (rejection != null && (!rejectFromWorkerOnly
                            || getWorkerEventLoopGroup().next().inEventLoop())) throw rejection;
                    super.runOnContext(action);
                }

                @Override public void drainLogOutputs(Handler<AsyncResult<Void>> handler) {
                    var failure = stopFailure;
                    if (failure != null) handler.handle(Future.failedFuture(failure));
                    else super.drainLogOutputs(handler);
                }
            };
            application.setClusterConfig(new ClusterConfig("local"));
            application.setClustered(false);
            application.setEndPointConfig(new HttpServerConfig().setHost(HOST).setPort(0).setRootPath("/logs"));
            application.setLoggerConfig(new LoggerConfig().setAnnounceAddress("couchbase-logs-it")
                    .setPushBatchSize(4).setDataProviderConnectionOptions(options(environment, credential)));
            application.setLoggerApplicationSpi(new LoggerApplicationSpi() {
                @Override public void dataProviderInitialized(DataSourceProvider provider) {
                    ready.complete(Future.succeededFuture(provider));
                }

                @Override public void dataProviderInitializingException(Throwable cause) {
                    ready.complete(Future.failedFuture(cause));
                }

                @Override public void logCaught(Log log, Handler<Boolean> handler) { handler.handle(true); }

                @Override public void beforePushLogs(QueueCache<JsonObject> logs, Handler<Boolean> handler) {
                    handler.handle(true);
                }

                @Override public void initLogStoreProvider(Handler<AsyncResult<LogStoreProvider>> handler) {
                    throw new AssertionError("Expected the built-in Couchbase store");
                }
            });
        }

        private void start() throws Exception {
            CouchBaseLogStoreIT.<AppRookApplication>success(application::deploy);
            deployed = true;
        }

        private CouchBaseProvider deploy() throws Exception {
            start();
            var result = ready.get(9, TimeUnit.SECONDS);
            assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
            return assertInstanceOf(CouchBaseProvider.class, result.result());
        }

        private CouchBaseLogStoreProvider store() {
            return assertInstanceOf(CouchBaseLogStoreProvider.class, application.getStoreProvider());
        }

        @Override public void close() throws Exception {
            Cluster cluster = application.getStoreProvider() instanceof CouchBaseLogStoreProvider store
                    ? store.getDataSource() : null;
            try {
                if (deployed && !stopped) CouchBaseLogStoreIT.<Void>success(application::stopApplication);
            } finally {
                if (cluster != null) cluster.disconnect();
                environment.shutdown();
                var web = application.webServer();
                if (web != null && web.isListening()) CouchBaseLogStoreIT.<Void>success(web.stopGracefully()::onComplete);
                var context = application.getContextEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
                var worker = application.getWorkerEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
                context.get(5, TimeUnit.SECONDS);
                worker.get(5, TimeUnit.SECONDS);
            }
        }
    }
}
