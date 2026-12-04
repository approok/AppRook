package com.approok.examples.queue;

import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.approok.cache.CacheConfig;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueEntryStatus;
import com.approok.core.worker.AbstractQueueEntry;
import com.approok.core.worker.QueueEntryImpl;
import com.approok.core.worker.QueueWorker;
import com.approok.examples.support.ConfiguredStandalone;
import com.approok.examples.support.ExampleSupport;

/** Submits invoice jobs through the queue manager and observes the worker's final statuses. */
public final class QueueWorkerExample {

    private QueueWorkerExample() {
    }

    /**
     * Runs a named worker with the polling interval, concurrency and sample jobs set in JSON.
     *
     * @param args empty or {@code -c --f <path>} to use a custom configuration
     * @throws Exception if the app or worker fails or the job results are incomplete
     */
    public static void main(String[] args) throws Exception {
        var config = ExampleSupport.readConfig("/examples/queue/invoice-worker.json", args);
        try (var runtime = new ConfiguredStandalone(config)) {
            var app = runtime.start();
            var settings = app.appConfig();
            String workerName = settings.getString("workerName");
            int concurrency = settings.getInteger("concurrency");
            long pollingInterval = settings.getLong("pollingIntervalMillis");
            String rejectedJob = settings.getString("rejectedJob");
            var jobs = settings.getJsonArray("jobs");
            var processed = new CountDownLatch(jobs.size());

            var queueConfig = new CacheConfig<QueueEntryImpl>(workerName + "-example-queue")
                    .setCacheMode(CacheMode.LOCAL);
            var worker = Objects.requireNonNull(
                    QueueWorker.create(app, workerName, queueConfig, concurrency, pollingInterval, 0, false),
                    "Could not create the queue worker");

            try {
                ExampleSupport.<Void>await(done -> worker.build(ready -> done.handle(
                        com.approok.core.async.Future.succeededFuture())));
                worker.setOnExecute(execution -> {
                    Object invoice = execution.getQueueEntry().getVal();
                    if (Objects.equals(invoice, rejectedJob)) {
                        execution.fail();
                        System.out.println("Rejected " + invoice);
                    } else {
                        execution.finish();
                        System.out.println("Processed " + invoice);
                    }
                    processed.countDown();
                });

                long expectedFailures = 0;
                for (int i = 0; i < jobs.size(); i++) {
                    String invoice = jobs.getString(i);
                    ExampleSupport.await(app.queueManager().addQueueEntries(workerName, AbstractQueueEntry.create(invoice)));
                    if (Objects.equals(invoice, rejectedJob)) {
                        expectedFailures++;
                    }
                }
                worker.exucute(); // AppRook's API for starting the worker's polling loop.

                if (!processed.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Timed out waiting for queue worker " + workerName);
                }
                long finished = worker.getSize(QueueEntryStatus.FINISHED);
                long failed = worker.getSize(QueueEntryStatus.FAILED);
                if (failed != expectedFailures || finished != jobs.size() - expectedFailures) {
                    throw new IllegalStateException("Unexpected queue results for " + workerName);
                }
                System.out.printf("Worker %s (concurrency %d): %d finished, %d failed%n", workerName, concurrency,
                        finished, failed);
            } finally {
                if (worker.getQueueCache().getCache() != null) {
                    worker.dispose();
                } else {
                    worker.shutdownGracefully(0, 5, TimeUnit.SECONDS);
                }
                worker.getWorkerEventLoopGroup().terminationFuture().get(10, TimeUnit.SECONDS);
            }
        }
    }
}
