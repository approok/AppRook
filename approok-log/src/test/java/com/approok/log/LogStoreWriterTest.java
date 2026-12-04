package com.approok.log;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.type.LogLevel;
import com.approok.log.config.LoggerConfig;
import com.approok.log.store.AcknowledgingLogStoreProvider;
import com.approok.log.store.AcknowledgingLogStoreProvider.Outcome;
import com.approok.log.store.AcknowledgingLogStoreProvider.Write;
import com.approok.log.store.CouchBaseLogStoreProvider;
import com.approok.log.store.MongoDbLogStoreProvider;
import com.approok.provider.core.DataSourceProvider;
import org.junit.jupiter.api.Test;

class LogStoreWriterTest {
    @Test
    void retriesOnlyUnconfirmedRecordsAndStopsAtTheAttemptLimit() throws Exception {
        Map<String, String> ids = new ConcurrentHashMap<>();
        Map<String, Integer> attempts = new ConcurrentHashMap<>();
        var identitiesChanged = new CompletableFuture<String>();
        var store = new Store((records, handler) -> {
            var outcomes = records.stream().map(record -> {
                var message = record.document().getString("message");
                var previous = ids.putIfAbsent(message, record.id());
                if (previous != null && !previous.equals(record.id())) identitiesChanged.complete(message);
                int attempt = attempts.merge(message, 1, Integer::sum);
                return switch (message) {
                    case "stored" -> Outcome.STORED;
                    case "temporary" -> attempt == 1 ? Outcome.RETRY : Outcome.STORED;
                    case "invalid" -> Outcome.REJECTED;
                    default -> Outcome.RETRY;
                };
            }).toList();
            handler.handle(Future.succeededFuture(outcomes));
        });
        var writer = new LogStoreWriter(4, () -> 4, () -> store, handler -> handler.handle(true));
        for (String message : List.of("stored", "temporary", "invalid", "offline")) {
            writer.offer(new JsonObject().put("message", message));
        }
        var stopped = new CompletableFuture<Void>();
        writer.stop(() -> stopped.complete(null));
        stopped.get(6, TimeUnit.SECONDS);

        assertFalse(identitiesChanged.isDone(), () -> "Identity changed for " + identitiesChanged.getNow(null));
        assertEquals(Map.of("stored", 1, "temporary", 2, "invalid", 1, "offline", 3), attempts);
        assertEquals(new LoggerApplication.LogPersistenceStats(2, 5, 3, 2, 0), writer.stats());
    }

    @Test
    void aNewArrivalRechecksTheWriteHookEvenWhenTheQueueIsFull() throws Exception {
        var vetoed = new CompletableFuture<Void>();
        var decisions = new AtomicInteger();
        var store = new Store((records, handler) ->
                handler.handle(Future.succeededFuture(List.of(Outcome.STORED))));
        var writer = new LogStoreWriter(1, () -> 1, () -> store, handler -> {
            if (decisions.getAndIncrement() == 0) {
                handler.handle(false);
                vetoed.complete(null);
            } else {
                handler.handle(true);
            }
        });
        writer.offer(new JsonObject().put("message", "first"));
        vetoed.get(2, TimeUnit.SECONDS);
        writer.offer(new JsonObject().put("message", "full queue"));
        var stopped = new CompletableFuture<Void>();
        writer.stop(() -> stopped.complete(null));
        stopped.get(2, TimeUnit.SECONDS);

        assertEquals(2, decisions.get());
        assertEquals(new LoggerApplication.LogPersistenceStats(1, 0, 0, 1, 0), writer.stats());
    }

    @Test
    void aMissingStoreReplyRetriesTheSameIdentityAndLetsTheNextRecordProgress() throws Exception {
        var submitted = new LinkedBlockingQueue<Submission>();
        var store = new Store((records, handler) -> submitted.add(new Submission(records.getFirst(), handler)));
        var writer = new LogStoreWriter(2, () -> 1, () -> store, handler -> handler.handle(true), 500, 600);
        try {
            writer.offer(new JsonObject().put("message", "timed out"));
            var first = submitted.poll(3, TimeUnit.SECONDS);
            assertNotNull(first);
            writer.offer(new JsonObject().put("message", "next"));
            var retry = submitted.poll(3, TimeUnit.SECONDS);
            assertNotNull(retry);
            assertEquals(first.write().id(), retry.write().id());
            first.reply().handle(Future.succeededFuture(List.of(Outcome.STORED)));
            assertEquals(0, writer.stats().stored());
            retry.reply().handle(Future.succeededFuture(List.of(Outcome.STORED)));
            var next = submitted.poll(3, TimeUnit.SECONDS);
            assertNotNull(next);
            assertEquals("next", next.write().document().getString("message"));
            next.reply().handle(Future.succeededFuture(List.of(Outcome.STORED)));
            assertEquals(new LoggerApplication.LogPersistenceStats(2, 1, 1, 0, 0), writer.stats());
        } finally {
            writer.stop(() -> {});
        }
    }

    @Test
    void aMissingSpiDecisionDropsOnlyItsBatchAndIgnoresLatePermission() throws Exception {
        var firstDecision = new CompletableFuture<Handler<Boolean>>();
        var writes = new LinkedBlockingQueue<String>();
        var store = new Store((records, handler) -> {
            writes.add(records.getFirst().document().getString("message"));
            handler.handle(Future.succeededFuture(List.of(Outcome.STORED)));
        });
        var writer = new LogStoreWriter(2, () -> 1, () -> store, decision -> {
            if (!firstDecision.complete(decision)) decision.handle(true);
        }, 400, 2_000);
        try {
            writer.offer(new JsonObject().put("message", "no permission"));
            var late = firstDecision.get(2, TimeUnit.SECONDS);
            writer.offer(new JsonObject().put("message", "next"));
            awaitCondition(() -> writer.stats().stored() == 1);
            late.handle(true);

            assertEquals(List.of("next"), List.copyOf(writes));
            assertEquals(new LoggerApplication.LogPersistenceStats(1, 0, 0, 1, 0), writer.stats());
        } finally {
            writer.stop(() -> {});
        }
    }

    @Test
    void builtInProvidersRejectOverlappingAcknowledgedWritesBeforeQueuingMoreWork() throws Exception {
        var runtime = AppRookConfig.defaultConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        var context = new Context(runtime) {};
        var settings = new LoggerConfig();
        var stores = List.of(new MongoDbLogStoreProvider(context, settings),
                new CouchBaseLogStoreProvider(context, settings));
        try {
            for (AcknowledgingLogStoreProvider store : stores) {
                var release = new CountDownLatch(1);
                var workerBlocked = new CompletableFuture<Void>();
                context.runOnWorker(ignored -> {
                    workerBlocked.complete(null);
                    try {
                        release.await(4, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                });
                try {
                    workerBlocked.get(2, TimeUnit.SECONDS);
                    var pending = new CompletableFuture<AsyncResult<List<Outcome>>>();
                    var refused = new CompletableFuture<AsyncResult<List<Outcome>>>();
                    var batch = List.of(new Write("probe", new JsonObject()));
                    store.writeBatch(batch, pending::complete);
                    store.writeBatch(batch, refused::complete);
                    assertInstanceOf(RejectedExecutionException.class, refused.get(1, TimeUnit.SECONDS).cause());
                    assertFalse(pending.isDone());
                    release.countDown();
                    assertEquals(List.of(Outcome.REJECTED), pending.get(2, TimeUnit.SECONDS).result());
                } finally {
                    release.countDown();
                }
            }
        } finally {
            var contextStopped = context.getContextEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
            var workerStopped = context.getWorkerEventLoopGroup().shutdownGracefully(0, 2, TimeUnit.SECONDS);
            contextStopped.get(4, TimeUnit.SECONDS);
            workerStopped.get(4, TimeUnit.SECONDS);
        }
    }

    @Test
    void stopCountsOutstandingRecordsWhenTheStoreNeverAcknowledges() throws Exception {
        var started = new CompletableFuture<Handler<AsyncResult<List<Outcome>>>>();
        var store = new Store((records, handler) -> started.complete(handler));
        var writer = new LogStoreWriter(2, () -> 1, () -> store, handler -> handler.handle(true), 500, 30_000);
        writer.offer(new JsonObject().put("message", "in flight"));
        var lateReply = started.get(2, TimeUnit.SECONDS);
        writer.offer(new JsonObject().put("message", "waiting"));

        var stopped = new CompletableFuture<Void>();
        writer.stop(() -> stopped.complete(null));
        stopped.get(7, TimeUnit.SECONDS);
        lateReply.handle(Future.succeededFuture(List.of(Outcome.STORED)));

        assertEquals(new LoggerApplication.LogPersistenceStats(0, 0, 0, 2, 0), writer.stats());
    }

    private static void awaitCondition(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) Thread.sleep(10);
        assertTrue(condition.getAsBoolean());
    }

    private record Submission(Write write, Handler<AsyncResult<List<Outcome>>> reply) {}

    private record Store(BiConsumer<List<Write>, Handler<AsyncResult<List<Outcome>>>> write)
            implements AcknowledgingLogStoreProvider {
        @Override public void writeBatch(List<Write> records, Handler<AsyncResult<List<Outcome>>> handler) {
            write.accept(records, handler);
        }
        @Override public LoggerConfig getLoggerConfig() { throw new AssertionError(); }
        @Override public void initConnection(Handler<AsyncResult<DataSourceProvider>> handler) { throw new AssertionError(); }
        @Override public void fetchLogs(List<LogLevel> levels, String trackingId, String source, String content,
                List<Long> dates, int size, Handler<AsyncResult<JsonArray>> handler) { throw new AssertionError(); }
        @Override public void insertLogs(JsonArray logs) { throw new AssertionError(); }
    }
}
