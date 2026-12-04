package com.approok.log;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.log.LoggerApplication.LogPersistenceStats;
import com.approok.log.store.AcknowledgingLogStoreProvider;
import com.approok.log.store.AcknowledgingLogStoreProvider.Outcome;
import com.approok.log.store.AcknowledgingLogStoreProvider.Write;
import com.approok.log.store.LogStoreProvider;
import org.bson.types.ObjectId;

/** Keeps pending database writes independent of the recent-log cache. */
final class LogStoreWriter {
    private static final int FLUSH_INTERVAL_MS = 100;
    private static final int RETRY_DELAY_MS = 250;
    private static final int MAX_ATTEMPTS = 3;
    private static final int HOOK_TIMEOUT_MS = 1_000;
    private static final int WRITE_TIMEOUT_MS = 5_000;
    private static final int STOP_TIMEOUT_MS = 5_000;

    private final int capacity;
    private final LongSupplier batchSize;
    private final Supplier<LogStoreProvider> store;
    private final Consumer<Handler<Boolean>> beforeWrite;
    private final long hookTimeoutNanos;
    private final long writeTimeoutNanos;
    private final ArrayDeque<Write> pending = new ArrayDeque<>();
    private final CompletableFuture<Void> stopped = new CompletableFuture<>();
    private ScheduledThreadPoolExecutor scheduler;
    private boolean fullFlushScheduled;
    private Batch active;
    private boolean awaitingPermission;
    private long activeDeadline;
    private Batch retry;
    private long retryAt;
    private boolean vetoed;
    private boolean stopping;
    private long stopAt;
    private long stored;
    private long failedAttempts;
    private long retried;
    private long dropped;

    LogStoreWriter(long capacity, LongSupplier batchSize, Supplier<LogStoreProvider> store,
            Consumer<Handler<Boolean>> beforeWrite) {
        this(capacity, batchSize, store, beforeWrite, HOOK_TIMEOUT_MS, WRITE_TIMEOUT_MS);
    }

    LogStoreWriter(long capacity, LongSupplier batchSize, Supplier<LogStoreProvider> store,
            Consumer<Handler<Boolean>> beforeWrite, long hookTimeoutMs, long writeTimeoutMs) {
        this.capacity = (int) Math.clamp(capacity, 0, Integer.MAX_VALUE);
        this.batchSize = batchSize;
        this.store = store;
        this.beforeWrite = beforeWrite;
        hookTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(hookTimeoutMs);
        writeTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(writeTimeoutMs);
    }

    synchronized void offer(JsonObject document) {
        vetoed = false;
        if (stopping || outstanding() >= capacity) {
            dropped++;
            return;
        }
        if (scheduler == null) {
            scheduler = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("approok-log-store").factory());
            scheduler.scheduleWithFixedDelay(this::flush, FLUSH_INTERVAL_MS, FLUSH_INTERVAL_MS, TimeUnit.MILLISECONDS);
        }
        pending.addLast(new Write(ObjectId.get().toHexString(), JsonObject.fromMap(document.toMap())));
        requestFullFlush();
    }

    void stop(Runnable completion) {
        boolean alreadyEmpty;
        synchronized (this) {
            if (!stopping) {
                stopping = true;
                stopAt = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(STOP_TIMEOUT_MS);
            }
            alreadyEmpty = outstanding() == 0;
        }
        if (alreadyEmpty) finish();
        stopped.thenRun(completion);
    }

    synchronized LogPersistenceStats stats() {
        return new LogPersistenceStats(stored, failedAttempts, retried, dropped, outstanding());
    }

    private int outstanding() {
        return pending.size() + (active == null ? 0 : active.records().size())
                + (retry == null ? 0 : retry.records().size());
    }

    private void requestFullFlush() {
        if (stopping || active != null || retry != null || vetoed || fullFlushScheduled || pending.isEmpty()
                || pending.size() < batchSize.getAsLong()) return;
        fullFlushScheduled = true;
        scheduler.execute(() -> {
            synchronized (this) {
                fullFlushScheduled = false;
            }
            flush();
        });
    }

    private void flush() {
        Batch batch = null;
        boolean done;
        synchronized (this) {
            long now = System.nanoTime();
            done = stopping && (outstanding() == 0 || now - stopAt >= 0);
            if (done) {
                dropped += outstanding();
                pending.clear();
                active = retry = null;
            } else {
                expireActive(now);
                if (active == null) {
                    batch = nextBatch(now);
                    active = batch;
                    if (batch != null) {
                        awaitingPermission = batch.attempt() == 1;
                        activeDeadline = now + (awaitingPermission ? hookTimeoutNanos : writeTimeoutNanos);
                    }
                }
            }
        }
        if (done) {
            finish();
        } else if (batch != null) {
            if (batch.attempt() == 1) requestPermission(batch);
            else write(batch);
        }
    }

    private void expireActive(long now) {
        if (active == null || now - activeDeadline < 0) return;
        if (awaitingPermission) {
            // With no consent, discard this batch without sending it to the store.
            dropped += active.records().size();
            active = null;
        } else {
            applyResults(active, null, now);
        }
    }

    private Batch nextBatch(long now) {
        if (retry != null) {
            if (now - retryAt < 0) return null;
            var batch = retry;
            retry = null;
            return batch;
        }
        if (pending.isEmpty() || vetoed) return null;
        long limit = batchSize.getAsLong();
        int count = limit <= 0 ? pending.size() : (int) Math.min(limit, pending.size());
        var records = new ArrayList<Write>(count);
        for (int index = 0; index < count; index++) records.add(pending.removeFirst());
        return new Batch(List.copyOf(records), 1);
    }

    private void requestPermission(Batch batch) {
        try {
            beforeWrite.accept(allowed -> onPermission(batch, Boolean.TRUE.equals(allowed)));
        } catch (RuntimeException failure) {
            onPermission(batch, false);
        }
    }

    private void onPermission(Batch batch, boolean allowed) {
        synchronized (this) {
            if (active != batch || !awaitingPermission) return;
            long now = System.nanoTime();
            if (stopping && now - stopAt >= 0) return;
            expireActive(now);
            if (active != batch) return;
            if (!allowed) {
                batch.records().reversed().forEach(pending::addFirst);
                // A veto stays effective while the receiver is idle.
                vetoed = true;
                active = null;
                return;
            }
            awaitingPermission = false;
            activeDeadline = now + writeTimeoutNanos;
        }
        write(batch);
    }

    private void write(Batch batch) {
        synchronized (this) {
            if (active != batch) return;
            long now = System.nanoTime();
            if (stopping && now - stopAt >= 0) return;
            expireActive(now);
            if (active != batch) return;
            if (batch.attempt() > 1) retried += batch.records().size();
        }
        if (!(store.get() instanceof AcknowledgingLogStoreProvider provider)) {
            complete(batch, Collections.nCopies(batch.records().size(), Outcome.REJECTED));
            return;
        }
        try {
            provider.writeBatch(batch.records(), response ->
                    complete(batch, response.succeeded() ? response.result() : null));
        } catch (RuntimeException failure) {
            complete(batch, null);
        }
    }

    private synchronized void complete(Batch batch, List<Outcome> results) {
        if (active != batch || awaitingPermission) return;
        long now = System.nanoTime();
        if (stopping && now - stopAt >= 0) return;
        expireActive(now);
        if (active != batch) return;
        applyResults(batch, results, now);
    }

    private void applyResults(Batch batch, List<Outcome> results, long now) {
        var retryable = new ArrayList<Write>();
        var records = batch.records();
        boolean complete = results != null && results.size() == records.size();
        for (int index = 0; index < records.size(); index++) {
            var outcome = complete ? results.get(index) : Outcome.RETRY;
            if (outcome == Outcome.STORED) {
                stored++;
            } else {
                failedAttempts++;
                if (outcome != Outcome.REJECTED && batch.attempt() < MAX_ATTEMPTS) retryable.add(records.get(index));
                else dropped++;
            }
        }
        active = null;
        if (!retryable.isEmpty()) {
            retry = new Batch(List.copyOf(retryable), batch.attempt() + 1);
            retryAt = now + TimeUnit.MILLISECONDS.toNanos((long) RETRY_DELAY_MS * batch.attempt());
        }
        requestFullFlush();
    }

    private void finish() {
        if (scheduler != null) scheduler.shutdown();
        stopped.complete(null);
    }

    private record Batch(List<Write> records, int attempt) {}
}
