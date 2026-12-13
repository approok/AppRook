package com.approok.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.bson.Document;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.cache.QueueCache;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Log;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.LogStoreProvider;
import com.approok.log.store.AcknowledgingLogStoreProvider.Outcome;
import com.approok.log.store.AcknowledgingLogStoreProvider.Write;
import com.approok.log.store.MongoDbLogStoreProvider;
import com.approok.provider.DataSourceProviderBuilder;
import com.approok.provider.core.DataSourceProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.mongodb.MongoDbConnectionOptions;
import com.approok.provider.mongodb.MongoDbConnectionPool;
import com.approok.provider.mongodb.MongoDbProvider;
import com.approok.web.config.HttpServerConfig;
import com.mongodb.AuthenticationMechanism;
import com.mongodb.ConnectionString;
import com.mongodb.MongoClientSettings;
import com.mongodb.MongoCredential;
import com.mongodb.MongoSocketException;
import com.mongodb.MongoTimeoutException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;

/**
 * Opt-in tests against a dedicated MongoDB replica set forwarded to loopback.
 * Start the fixture with enableTestCommands=1 for the delayed-command tests.
 */
@Timeout(20)
class MongoDbLogStoreIT {
    private static final String REPLICA_SET = "approok-it";
    private static final String HOST = "127.0.0.1";
    private static final String USER = System.getenv("APPROOK_IT_MONGODB_USER");
    private static final String PASSWORD = System.getenv("APPROOK_IT_MONGODB_PASSWORD");
    private static final int READ_LIMIT = 32;
    private static int port;

    @BeforeAll
    static void requireReplicaSet() {
        String configuredPort = System.getenv("APPROOK_IT_MONGODB_PORT");
        assertNotNull(configuredPort, "Forward a dedicated approok-it replica set and set APPROOK_IT_MONGODB_PORT");
        assertEquals(USER == null, PASSWORD == null, "Set both MongoDB authentication variables together");
        port = Integer.parseInt(configuredPort);
        try (MongoClient client = nativeClient()) {
            Document hello = client.getDatabase("admin").runCommand(new Document("hello", 1));
            assertEquals(REPLICA_SET, hello.getString("setName"));
            assertTrue(hello.getBoolean("isWritablePrimary", false));
            var version = client.getDatabase("admin").runCommand(new Document("buildInfo", 1)).getString("version");
            System.out.println("MongoDB replica-set " + REPLICA_SET + ", server " + version);
        }
    }

    @Test
    void builderUsesTheForwardedReplicaSetAndKeepsItsSharedClient() throws Exception {
        var pool = new MongoDbConnectionPool().setConnectionOptions(options(port, "admin"));
        MongoDbProvider provider = assertInstanceOf(MongoDbProvider.class, success(DataSourceProviderBuilder.noSqlProvider()
                .setConnectionType(ConnectionType.MongoDB).setNoSQLConnectionPool(pool)::build));
        assertSame(pool, provider.getConnectionPool());
        try (MongoClient client = success(provider::getConnection)) {
            var hello = client.getDatabase("admin").runCommand(new Document("hello", 1));
            assertEquals(REPLICA_SET, hello.getString("setName"));
            assertTrue(hello.getBoolean("isWritablePrimary", false));
            provider.releaseConnection(client);
            assertSame(client, MongoDbLogStoreIT.<MongoClient>success(provider::getConnection));
        }
    }

    @Test
    void sharedClientRecoversAfterTheServerDropsAConnection() throws Exception {
        try (var observer = nativeClient();
                var pool = new MongoDbConnectionPool().setConnectionOptions(options(port, "admin"))) {
            MongoDbProvider provider = assertInstanceOf(MongoDbProvider.class, success(DataSourceProviderBuilder.noSqlProvider()
                    .setConnectionType(ConnectionType.MongoDB).setNoSQLConnectionPool(pool)::build));
            MongoClient client = success(provider::getConnection);
            var admin = observer.getDatabase("admin");
            var target = client.getDatabase("admin");
            var ping = new Document("ping", 1);
            assertEquals(1.0, target.runCommand(ping).getDouble("ok"));
            admin.runCommand(new Document("configureFailPoint", "failCommand")
                    .append("mode", new Document("times", 1))
                    .append("data", new Document("failCommands", List.of("ping"))
                            .append("appName", "approok-mongo-log-it").append("closeConnection", true)));
            try {
                assertThrows(MongoSocketException.class, () -> target.runCommand(ping));
            } finally {
                admin.runCommand(new Document("configureFailPoint", "failCommand").append("mode", "off"));
            }
            assertSame(client, MongoDbLogStoreIT.<MongoClient>success(provider::getConnection));
            assertEquals(1.0, target.runCommand(ping).getDouble("ok"));
        }
    }

    @Test
    void collectionSupportsFilteredUpdatesDeletionAndTransactionRollback() throws Exception {
        String database = "approok_crud_it_" + UUID.randomUUID().toString().replace("-", "");
        try (var pool = new MongoDbConnectionPool().setConnectionOptions(options(port, database))) {
            MongoDbProvider provider = assertInstanceOf(MongoDbProvider.class, success(DataSourceProviderBuilder.noSqlProvider()
                    .setConnectionType(ConnectionType.MongoDB).setNoSQLConnectionPool(pool)::build));
            MongoClient client = success(provider::getConnection);
            try {
                MongoCollection<Document> orders = success(handler -> provider.createCollection(database, "orders", handler));
                var id = new Document("_id", "order-1");
                orders.insertOne(new Document(id).append("amount", 5));
                assertEquals(1, orders.updateOne(id, new Document("$inc", new Document("amount", 2))).getModifiedCount());
                MongoCollection<Document> reader = success(handler -> provider.getCollection(database, "orders", handler));
                assertEquals(7, reader.find(id).first().getInteger("amount"));
                try (var session = client.startSession()) {
                    session.startTransaction();
                    assertEquals(1, orders.deleteOne(session, id).getDeletedCount());
                    assertNull(reader.find(session, id).first());
                    session.abortTransaction();
                }
                assertEquals(7, reader.find(id).first().getInteger("amount"));
                assertEquals(1, orders.deleteOne(id).getDeletedCount());
                assertNull(reader.find(id).first());
            } finally {
                client.getDatabase(database).drop();
                provider.releaseConnection(client);
            }
        }
    }

    @Test
    void logStoreReportsAnUnreachableMongoDbThroughItsInitializationCallback() throws Exception {
        try (var unused = new ServerSocket()) {
            unused.bind(new InetSocketAddress(InetAddress.getByName(HOST), 0));
            var config = new LoggerConfig().setDataProviderConnectionOptions(options(unused.getLocalPort(), "admin"));
            var store = new MongoDbLogStoreProvider(null, config);
            try {
                var result = MongoDbLogStoreIT.<DataSourceProvider>await(store::initConnection);
                assertTrue(result.failed(), "An endpoint that cannot speak MongoDB must fail initialization");
                assertInstanceOf(MongoTimeoutException.class, result.cause());
            } finally {
                if (store.getDataSource() != null) store.getDataSource().close();
            }
        }
    }

    @Test
    void loggerWritesABatchAndFetchesFilteredLogsInDescendingOrder() throws Exception {
        try (var fixture = new LoggerFixture()) {
            fixture.deploy();
            var store = fixture.store();
            var receiver = fixture.application.getLogReceiver();
            var written = new CompletableFuture<Void>();
            fixture.application.runOnContext(ignored -> {
                receiver.insertLog(log("newer match", LogLevel.INFO, "order", 3000));
                receiver.insertLog(log("older match", LogLevel.INFO, "order", 2000));
                receiver.insertLog(log("wrong tracking match", LogLevel.INFO, "other", 3500));
                receiver.insertLog(log("wrong level match", LogLevel.WARNING, "order", 2500));
                receiver.insertLog(log("outside range match", LogLevel.INFO, "order", 1000));
                receiver.insertLog(log("unrelated text", LogLevel.INFO, "order", 2200));
                written.complete(null);
            });
            written.get(5, TimeUnit.SECONDS);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (fixture.application.getLogPersistenceStats().stored() < 6 && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals(6, fixture.application.getLogPersistenceStats().stored());

            JsonArray rows = success(handler -> store.fetchLogs(List.of(LogLevel.INFO), "order", null, "match",
                    List.of(1000L, 4000L), 10, handler));
            assertEquals(List.of("newer match", "older match"),
                    rows.streamAsJsonObject().map(row -> row.getString("message")).toList());
            assertNotNull(rows.getJsonObject(0).getString("date"));
            JsonArray limited = success(handler -> store.fetchLogs(List.of(LogLevel.INFO), "order", null, "match",
                    List.of(1000L, 4000L), 1, handler));
            assertEquals(1, limited.size());
            assertEquals("newer match", limited.getJsonObject(0).getString("message"));
            try (MongoClient observer = nativeClient()) {
                assertEquals(6, observer.getDatabase(fixture.database)
                        .getCollection(fixture.application.getLoggerConfig().getAnnounceAddress()).countDocuments());
            }
        }
    }

    @Test
    void readFailureCompletesTheExistingCallback() throws Exception {
        try (var fixture = new LoggerFixture()) {
            fixture.deploy();
            MongoDbLogStoreProvider store = fixture.store();
            store.getDataSource().close();
            for (int i = 0; i <= READ_LIMIT; i++) {
                var failed = MongoDbLogStoreIT.<JsonArray>await(handler ->
                        store.fetchLogs(null, null, null, null, List.of(-1L, -1L), 10, handler));
                assertTrue(failed.failed());
                assertInstanceOf(IllegalStateException.class, failed.cause());
            }
        }
    }

    @Test
    void stoppingTheApplicationClosesItsMongoDbClient() throws Exception {
        try (var fixture = new LoggerFixture()) {
            MongoDbProvider provider = fixture.deploy();
            MongoClient client = fixture.store().getDataSource();
            assertEquals(REPLICA_SET, client.getDatabase("admin").runCommand(new Document("hello", 1)).getString("setName"));
            fixture.stop();
            assertThrows(IllegalStateException.class, () -> client.getDatabase("admin").runCommand(new Document("ping", 1)));
            assertTrue(MongoDbLogStoreIT.<MongoClient>await(provider::getConnection).failed());
            fixture.application.getWorkerEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS)
                    .get(5, TimeUnit.SECONDS);
            var result = MongoDbLogStoreIT.<JsonArray>await(handler -> fixture.store()
                    .fetchLogs(null, null, null, null, List.of(-1L, -1L), 10, handler));
            assertTrue(result.failed());
            assertInstanceOf(IllegalStateException.class, result.cause());
        }
    }

    @Test
    void acknowledgedReplayKeepsOneDocumentAndReportsPartialRejection() throws Exception {
        try (var fixture = new LoggerFixture(port, true); MongoClient observer = nativeClient()) {
            fixture.deploy();
            var store = fixture.store();
            var collection = observer.getDatabase(fixture.database).getCollection("mongo-logs-it");
            String tracking = "replay-" + UUID.randomUUID();
            var entry = new Write(tracking, log("once", LogLevel.INFO, tracking, 2000).toJson());
            Write rejected = new Write("invalid-" + tracking, null);

            assertEquals(List.of(Outcome.REJECTED, Outcome.STORED),
                    MongoDbLogStoreIT.<List<Outcome>>success(handler -> store.writeBatch(List.of(rejected, entry), handler)));
            var changed = new Write(tracking, log("must not replace", LogLevel.INFO, tracking, 2000).toJson());
            assertEquals(List.of(Outcome.STORED),
                    MongoDbLogStoreIT.<List<Outcome>>success(handler -> store.writeBatch(List.of(changed), handler)));
            assertEquals(1, collection.countDocuments(new Document("trackingId", tracking)));
            assertEquals("once", collection.find(new Document("_id", tracking)).first().getString("message"));
        }
    }

    @Test
    void differentTextIdentitiesWithTheSameHexDigitsRemainSeparate() throws Exception {
        try (var fixture = new LoggerFixture(port, true); MongoClient observer = nativeClient()) {
            fixture.deploy();
            var store = fixture.store();
            var collection = observer.getDatabase(fixture.database).getCollection("mongo-logs-it");
            String lower = "abcdef000000000000000000";
            String upper = "ABCDEF000000000000000000";
            var matching = List.of(new Write(lower, log("lower", LogLevel.INFO, "lower", 2000).toJson()),
                    new Write(upper, log("upper", LogLevel.INFO, "upper", 2000).toJson()));
            for (int attempt = 0; attempt < 2; attempt++) {
                assertEquals(List.of(Outcome.STORED, Outcome.STORED),
                        MongoDbLogStoreIT.<List<Outcome>>success(handler -> store.writeBatch(matching, handler)));
            }
            assertEquals(2, collection.countDocuments());
            assertEquals("lower", collection.find(new Document("_id", new org.bson.types.ObjectId(lower)))
                    .first().getString("message"));
            assertEquals("upper", collection.find(new Document("_id", upper)).first().getString("message"));
        }
    }

    @Test
    void stoppingDuringInitializationDoesNotPublishAnOpenClient() throws Exception {
        try (var unreachable = new ServerSocket()) {
            unreachable.bind(new InetSocketAddress(InetAddress.getByName(HOST), 0));
            unreachable.setSoTimeout(4000);
            try (var fixture = new LoggerFixture(unreachable.getLocalPort())) {
                fixture.start();
                try (var inProgress = unreachable.accept()) {
                    assertFalse(fixture.storeReady.isDone());
                    fixture.stop();
                    assertThrows(ExecutionException.class, () -> fixture.storeReady.get(5, TimeUnit.SECONDS));
                    assertNull(fixture.store().getDataSource());
                }
            }
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"aggregate", "insert"})
    void delayedMongoCommandDoesNotBlockTheContext(String command) throws Exception {
        try (var fixture = new LoggerFixture(); MongoClient observer = nativeClient()) {
            fixture.deploy();
            var store = fixture.store();
            var admin = observer.getDatabase("admin");
            long nextEntry = delayCommand(admin, command);
            try {
                var fetched = new CompletableFuture<AsyncResult<JsonArray>>();
                if ("aggregate".equals(command)) {
                    store.fetchLogs(null, null, null, null, List.of(-1L, -1L), 10, result -> {
                        if (fixture.application.getContextEventLoopGroup().next().inEventLoop()) {
                            fetched.complete(result);
                        } else {
                            fetched.completeExceptionally(new AssertionError("Result did not return on the context"));
                        }
                    });
                } else {
                    store.insertLogs(new JsonArray().add(log("slow write", LogLevel.INFO, "order", 2000).toJson()));
                }
                awaitDelay(admin, nextEntry);
                var heartbeat = new CompletableFuture<Void>();
                fixture.application.runOnContext(ignored -> heartbeat.complete(null));
                heartbeat.get(1, TimeUnit.SECONDS);
                if ("aggregate".equals(command)) {
                    assertFalse(fetched.isDone(), "The query must still be delayed when the context runs");
                    assertTrue(fetched.get(5, TimeUnit.SECONDS).succeeded());
                } else {
                    JsonArray rows = success(handler -> store.fetchLogs(null, null, null, null,
                            List.of(-1L, -1L), 10, handler));
                    assertEquals("slow write", rows.getJsonObject(0).getString("message"));
                }
            } finally {
                admin.runCommand(new Document("configureFailPoint", "failCommand").append("mode", "off"));
            }
        }
    }

    @Test
    void delayedReadRejectsOverflowAndLetsLaterRequestsRun() throws Exception {
        try (var fixture = new LoggerFixture(); MongoClient observer = nativeClient()) {
            fixture.deploy();
            var store = fixture.store();
            var admin = observer.getDatabase("admin");
            long nextEntry = delayCommand(admin, "aggregate");
            try {
                var admitted = new ArrayList<CompletableFuture<AsyncResult<JsonArray>>>();
                admitted.add(fetch(store));
                awaitDelay(admin, nextEntry);
                for (int i = 1; i < READ_LIMIT; i++) {
                    admitted.add(fetch(store));
                }
                var overflowReply = new CompletableFuture<AsyncResult<JsonArray>>();
                var overflowReplies = new AtomicInteger();
                store.fetchLogs(null, null, null, null, List.of(-1L, -1L), 10, result -> {
                    overflowReplies.incrementAndGet();
                    overflowReply.complete(result);
                });
                var overflow = overflowReply.get(1, TimeUnit.SECONDS);
                assertTrue(overflow.failed());
                assertInstanceOf(RejectedExecutionException.class, overflow.cause());
                assertFalse(admitted.getFirst().isDone(), "Overflow must be rejected while MongoDB is still delayed");
                for (var pending : admitted) {
                    assertTrue(pending.get(5, TimeUnit.SECONDS).succeeded());
                }
                assertTrue(fetch(store).get(1, TimeUnit.SECONDS).succeeded());
                assertEquals(1, overflowReplies.get());
            } finally {
                admin.runCommand(new Document("configureFailPoint", "failCommand").append("mode", "off"));
            }
        }
    }

    private static CompletableFuture<AsyncResult<JsonArray>> fetch(MongoDbLogStoreProvider store) {
        var result = new CompletableFuture<AsyncResult<JsonArray>>();
        store.fetchLogs(null, null, null, null, List.of(-1L, -1L), 10, result::complete);
        return result;
    }

    private static long delayCommand(MongoDatabase admin, String command) {
        var configured = admin.runCommand(new Document("configureFailPoint", "failCommand")
                .append("mode", new Document("times", 1))
                .append("data", new Document("failCommands", List.of(command))
                        .append("appName", "approok-mongo-log-it")
                        .append("blockConnection", true).append("blockTimeMS", 3500)));
        return ((Number) configured.get("count")).longValue() + 1;
    }

    private static void awaitDelay(MongoDatabase admin, long nextEntry) {
        admin.runCommand(new Document("waitForFailPoint", "failCommand")
                .append("timesEntered", nextEntry).append("maxTimeMS", 1500));
    }

    @ParameterizedTest
    @EnumSource
    void querySchedulingRejectionCompletesExactlyOnce(RejectedExecutor rejected) throws Exception {
        try (var fixture = new LoggerFixture()) {
            fixture.deploy();
            var rejection = new RejectedExecutionException("context rejected the read");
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
                for (int i = 0; i <= READ_LIMIT; i++) {
                    var result = MongoDbLogStoreIT.<JsonArray>await(handler -> fixture.store()
                            .fetchLogs(null, null, null, null, List.of(-1L, -1L), 10, reply -> {
                                replies.incrementAndGet();
                                handler.handle(reply);
                            }));
                    assertTrue(result.failed());
                    assertInstanceOf(RejectedExecutionException.class, result.cause());
                    if (rejected == RejectedExecutor.WORKER) {
                        if (i == 0) workerRejection = result.cause().getMessage();
                        assertEquals(workerRejection, result.cause().getMessage());
                    } else {
                        assertSame(rejection, result.cause());
                    }
                    assertEquals(i + 1, replies.get());
                }
            } finally {
                fixture.contextRejection = null;
            }
        }
    }

    private enum RejectedExecutor { WORKER, DISPATCH_CONTEXT, RESULT_CONTEXT }

    @Test
    void failedApplicationStopClosesTheClientAndPreservesTheOriginalError() throws Exception {
        try (var fixture = new LoggerFixture()) {
            var provider = fixture.deploy();
            var client = fixture.store().getDataSource();
            var failure = new IllegalStateException("simulated base shutdown error");
            fixture.stopFailure = failure;
            try {
                var result = MongoDbLogStoreIT.<Void>await(fixture.application::stopApplication);
                assertTrue(result.failed());
                assertSame(failure, result.cause());
                assertThrows(IllegalStateException.class,
                        () -> client.getDatabase("admin").runCommand(new Document("ping", 1)));
                assertTrue(MongoDbLogStoreIT.<MongoClient>await(provider::getConnection).failed());
            } finally {
                fixture.stopFailure = null;
            }
        }
    }

    private static MongoClient nativeClient() {
        var uri = new ConnectionString("mongodb://" + HOST + ":" + port
                + "/?directConnection=true&replicaSet=" + REPLICA_SET
                + "&serverSelectionTimeoutMS=2500&connectTimeoutMS=1000&socketTimeoutMS=8000");
        var settings = MongoClientSettings.builder().applyConnectionString(uri);
        if (USER != null) {
            settings.credential(MongoCredential.createScramSha256Credential(USER, "admin", PASSWORD.toCharArray()));
        }
        return MongoClients.create(settings.build());
    }

    private static MongoDbConnectionOptions options(int targetPort, String database) {
        var settings = new MongoDbConnectionOptions();
        settings.setHosts(List.of(HOST + ":" + targetPort));
        settings.setDatabase(database);
        if (USER != null) {
            settings.setUser(USER);
            settings.setPassword(PASSWORD);
            settings.setAuthenticationDb("admin");
            settings.setAuthMechanism(AuthenticationMechanism.SCRAM_SHA_256);
        }
        settings.setDirectConnection(true);
        settings.setReplicaSet(REPLICA_SET);
        settings.setServerSelectionTimeoutMS(1500);
        settings.setConnectTimeoutMS(800);
        settings.setReadTimeout(8000);
        settings.setAppName("approok-mongo-log-it");
        return settings;
    }

    private static Log log(String text, LogLevel level, String tracking, long timestamp) {
        var log = new Log(level, text);
        log.setTrackingId(tracking);
        log.setInstant(Instant.ofEpochMilli(timestamp));
        return log;
    }

    private static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        var completion = new CompletableFuture<AsyncResult<T>>();
        start.accept(completion::complete);
        return completion.get(5, TimeUnit.SECONDS);
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        var result = await(start);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
        return result.result();
    }

    private static final class LoggerFixture implements AutoCloseable {
        private final String database = "approok_logs_it_" + UUID.randomUUID().toString().replace("-", "");
        private final LoggerApplication application;
        private final CompletableFuture<DataSourceProvider> storeReady = new CompletableFuture<>();
        private boolean deployed;
        private boolean stopped;
        private volatile RejectedExecutionException contextRejection;
        private volatile boolean rejectFromWorkerOnly;
        private volatile RuntimeException stopFailure;

        private LoggerFixture() {
            this(port);
        }

        private LoggerFixture(int targetPort) {
            this(targetPort, false);
        }

        private LoggerFixture(int targetPort, boolean majorityWrites) {
            AppRookConfig config = AppRookConfig.defaultConfig();
            config.setContextThreadCount(1);
            config.setWorkerThreadCount(1);
            application = new LoggerApplication("mongo-log-integration", config) {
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
            application.setLoggerConfig(new LoggerConfig().setAnnounceAddress("mongo-logs-it")
                    .setPushBatchSize(6).setMongoMajorityWrites(majorityWrites)
                    .setDataProviderConnectionOptions(options(targetPort, database)));
            application.setLoggerApplicationSpi(new LoggerApplicationSpi() {
                @Override public void dataProviderInitialized(DataSourceProvider provider) { storeReady.complete(provider); }
                @Override public void dataProviderInitializingException(Throwable cause) { storeReady.completeExceptionally(cause); }
                @Override public void logCaught(Log log, Handler<Boolean> handler) { handler.handle(true); }
                @Override public void beforePushLogs(QueueCache<JsonObject> logs, Handler<Boolean> handler) { handler.handle(true); }
                @Override public void initLogStoreProvider(Handler<AsyncResult<LogStoreProvider>> handler) {
                    throw new AssertionError("The configured built-in MongoDB store must be used");
                }
            });
        }

        private MongoDbProvider deploy() throws Exception {
            start();
            return assertInstanceOf(MongoDbProvider.class, storeReady.get(5, TimeUnit.SECONDS));
        }

        private void start() throws Exception {
            MongoDbLogStoreIT.<AppRookApplication>success(application::deploy);
            deployed = true;
        }

        private MongoDbLogStoreProvider store() {
            return assertInstanceOf(MongoDbLogStoreProvider.class, application.getStoreProvider());
        }

        private void stop() throws Exception {
            MongoDbLogStoreIT.<Void>success(application::stopApplication);
            stopped = true;
        }

        @Override public void close() throws Exception {
            MongoClient client = application.getStoreProvider() instanceof MongoDbLogStoreProvider store
                    ? store.getDataSource() : null;
            try {
                if (deployed && !stopped) stop();
            } finally {
                if (client != null) client.close();
                var webServer = application.webServer();
                if (webServer != null && webServer.isListening()) {
                    MongoDbLogStoreIT.<Void>success(webServer.stopGracefully()::onComplete);
                }
                var context = application.getContextEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
                var worker = application.getWorkerEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS);
                context.get(5, TimeUnit.SECONDS);
                worker.get(5, TimeUnit.SECONDS);
                try (MongoClient observer = nativeClient()) {
                    observer.getDatabase(database).drop();
                }
            }
        }
    }
}
