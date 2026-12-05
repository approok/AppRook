package com.approok.examples.management;

import static com.approok.cache.query.expr.Q.key;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;

import java.util.Comparator;
import java.util.Objects;

import com.approok.cache.CacheConfig;
import com.approok.cache.QueueCache;
import com.approok.cache.QueueCacheConfig;
import com.approok.core.app.AppRookApplication;
import com.approok.core.async.Future;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.QueueEntryStatus;
import com.approok.core.worker.AbstractQueueEntry;
import com.approok.core.worker.QueueEntryImpl;
import com.approok.core.worker.QueueWorker;
import com.approok.examples.support.ExampleSupport;

/** Feeds a bounded order inbox into a worker so the management counters move during the demo. */
final class DemoQueues implements AutoCloseable {
    static final String INBOX = "demo.orders.inbox";
    static final String WORKER = "demo.orders.worker";
    static final String BACKING_CACHE = "demo.orders.jobs";
    static final int CAPACITY = 12;
    private static final int INBOX_TARGET = 8;
    private static final int WAITING_TARGET = 4;
    private static final int RETAINED_FAILURES = 6;
    private static final long FEED_INTERVAL_MS = 1_200;
    private static final long JOB_DURATION_MS = 2_400;

    private final AppRookApplication app;
    private final QueueCache<Long> inbox;
    private final QueueWorker<QueueEntryImpl> worker;
    private Thread feeder;
    private long jobSequence;

    private DemoQueues(AppRookApplication app, QueueCache<Long> inbox, QueueWorker<QueueEntryImpl> worker) {
        this.app = app;
        this.inbox = inbox;
        this.worker = worker;
    }

    static DemoQueues start(AppRookApplication app) throws Exception {
        var inboxConfig = new QueueCacheConfig<Long>(INBOX, QueueCapacityMode.HOLD_EXISTING, CAPACITY)
                .setCacheMode(CacheMode.LOCAL);
        QueueCache<Long> inbox = ExampleSupport.await(ready ->
                app.caching().createOrGetQueueCache(inboxConfig, cache -> ready.handle(Future.succeededFuture(cache))));
        var backing = new CacheConfig<QueueEntryImpl>(BACKING_CACHE).setCacheMode(CacheMode.LOCAL);
        var worker = Objects.requireNonNull(QueueWorker.create(app, WORKER, backing, 1, 250, 0, false),
                "Could not create the demo queue worker");
        var demo = new DemoQueues(app, inbox, worker);
        try {
            ExampleSupport.<QueueWorker<QueueEntryImpl>>await(ready ->
                    worker.build(built -> ready.handle(Future.succeededFuture(built))));
            for (int i = 0; i < INBOX_TARGET; i++) {
                demo.addOrder();
            }
            demo.forwardOrders();
            worker.setOnExecute(execution -> worker.getWorkerEventLoopGroup().schedule(() -> {
                long order = (Long) execution.getQueueEntry().getVal();
                if (order % 4 == 2) {
                    execution.fail();
                } else {
                    execution.release();
                }
            }, JOB_DURATION_MS, MILLISECONDS));
            worker.exucute();
            demo.feeder = Thread.ofVirtual().name("management-demo-orders").start(demo::feed);
            return demo;
        } catch (Exception failure) {
            try {
                demo.close();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void addOrder() throws Exception {
        long order = ++jobSequence;
        ExampleSupport.await(Objects.requireNonNull(inbox.putVal(order, order), "Demo order inbox is full"));
    }

    private void forwardOrders() throws Exception {
        long slots = WAITING_TARGET - worker.getSize(QueueEntryStatus.NEW);
        if (slots <= 0) return;
        var orders = inbox.localQuery((ignored, value) -> true).stream()
                .sorted(Comparator.comparingLong(entry -> entry.getValue().getSeqNum())).limit(slots).toList();
        for (var order : orders) {
            ExampleSupport.await(app.queueManager().addQueueEntries(WORKER, AbstractQueueEntry.create(order.getValue().getValue())));
            ExampleSupport.await(inbox.remove(key().eq(order.getKey()).end()));
        }
    }

    private void feed() {
        try {
            while (true) {
                Thread.sleep(FEED_INTERVAL_MS);
                if (inbox.getSize() < INBOX_TARGET) addOrder();
                forwardOrders();
                var failed = worker.getQueueCache().getAll(QueueEntryStatus.FAILED);
                if (failed.size() > RETAINED_FAILURES) {
                    worker.getQueueCache().remove(failed.getFirst().getValue());
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            app.logger().error(failure);
        }
    }

    @Override
    public void close() throws Exception {
        try {
            if (feeder != null) {
                feeder.interrupt();
                feeder.join();
            }
        } finally {
            worker.shutdownGracefully(0, 3, SECONDS);
            worker.getWorkerEventLoopGroup().terminationFuture().get(5, SECONDS);
        }
    }
}
