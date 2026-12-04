package com.approok.log.store;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.AcknowledgingLogStoreProvider.Outcome;
import com.approok.log.store.AcknowledgingLogStoreProvider.Write;
import com.mongodb.MongoBulkWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.ServerAddress;
import com.mongodb.WriteConcern;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.bulk.BulkWriteResult;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

class MongoDbLogAcknowledgementTest {
    private static final ObjectId LOG_ID = new ObjectId("100000000000000000000000");

    @Test
    void duplicateRemainsUnconfirmedUntilItIsVisibleAtMajority() throws Exception {
        var runtime = AppRookConfig.defaultConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var context = new Context(runtime) {};
        var defaults = new MongoDbLogStoreProvider(context, new LoggerConfig());
        var explicit = new MongoDbLogStoreProvider(context, new LoggerConfig().setMongoMajorityWrites(true));
        var database = new DuplicateRecord();
        var client = database.client();
        defaults.setDataSource(client);
        explicit.setDataSource(client);
        var write = new Write(LOG_ID.toHexString(), new JsonObject().put("message", "unchanged"));
        try {
            assertEquals(List.of(Outcome.RETRY), write(defaults, write));
            assertNull(database.readConcern, "The server's implicit policy cannot be inferred from a read");

            assertEquals(List.of(Outcome.RETRY), write(explicit, write));
            assertEquals(ReadConcern.MAJORITY, database.readConcern);
            assertEquals("majority", database.writeConcern.getWObject());

            database.majorityCommitted = true;
            assertEquals(List.of(Outcome.STORED), write(explicit, write));
            assertTrue(database.indexStarted.await(2, TimeUnit.SECONDS));
            assertEquals(List.of(Outcome.STORED), write(explicit, write));
        } finally {
            database.releaseIndex.countDown();
            var contextStopped = context.getContextEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
            var workerStopped = context.getWorkerEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
            contextStopped.get(4, TimeUnit.SECONDS);
            workerStopped.get(4, TimeUnit.SECONDS);
        }
    }

    private static List<Outcome> write(MongoDbLogStoreProvider store, Write write) throws Exception {
        var completed = new CompletableFuture<List<Outcome>>();
        store.writeBatch(List.of(write), result -> {
            if (result.succeeded()) completed.complete(result.result());
            else completed.completeExceptionally(result.cause());
        });
        return completed.get(3, TimeUnit.SECONDS);
    }

    private static <T> T driverInterface(Class<T> type, InvocationHandler implementation) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, implementation));
    }

    private static final class DuplicateRecord {
        private WriteConcern writeConcern = WriteConcern.ACKNOWLEDGED;
        private ReadConcern readConcern;
        private boolean majorityCommitted;
        private final CountDownLatch indexStarted = new CountDownLatch(1);
        private final CountDownLatch releaseIndex = new CountDownLatch(1);

        @SuppressWarnings("unchecked")
        private MongoClient client() {
            var found = driverInterface(FindIterable.class, (proxy, method, args) -> switch (method.getName()) {
                case "projection" -> proxy;
                case "forEach" -> {
                    if (!ReadConcern.MAJORITY.equals(readConcern) || majorityCommitted) {
                        ((Consumer<Document>) args[0]).accept(new Document("_id", LOG_ID));
                    }
                    yield null;
                }
                default -> throw new AssertionError(method);
            });
            var collection = driverInterface(MongoCollection.class, (proxy, method, args) -> switch (method.getName()) {
                case "withReadPreference" -> proxy;
                case "withWriteConcern" -> {
                    writeConcern = (WriteConcern) args[0];
                    yield proxy;
                }
                case "withReadConcern" -> {
                    readConcern = (ReadConcern) args[0];
                    yield proxy;
                }
                case "getWriteConcern" -> writeConcern;
                case "find" -> found;
                case "createIndex" -> {
                    indexStarted.countDown();
                    if (!releaseIndex.await(6, TimeUnit.SECONDS)) throw new AssertionError("Index still blocked");
                    yield "log_index";
                }
                case "bulkWrite" -> throw new MongoBulkWriteException(
                        BulkWriteResult.acknowledged(0, 0, 0, 0, List.of()),
                        List.of(new BulkWriteError(11000, "duplicate", new BsonDocument(), 0)),
                        null, new ServerAddress("127.0.0.1", 27017));
                default -> throw new AssertionError(method);
            });
            var database = driverInterface(MongoDatabase.class, (proxy, method, args) -> {
                if (method.getName().equals("getCollection")) return collection;
                throw new AssertionError(method);
            });
            return driverInterface(MongoClient.class, (proxy, method, args) -> {
                if (method.getName().equals("getDatabase")) return database;
                throw new AssertionError(method);
            });
        }
    }
}
