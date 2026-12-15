package com.approok.provider;

import java.sql.Connection;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.QueryResult;
import com.approok.provider.core.sql.SQLConnectionPool;
import com.approok.provider.core.sql.SQLConnectionPool.CheckoutLifecycle;
import com.approok.provider.core.sql.SQLProvider;

/** Owns one isolated live test pool. A successful query alone cannot certify its checkout. */
final class CloudPoolClose implements AutoCloseable {
    private final SQLConnectionPool pool;
    private final int expected;
    private final long timeout;
    private final long cleanup;
    private final ExecutorService executor;
    private final AtomicReference<Observation> pending = new AtomicReference<>();
    private final AtomicReference<Throwable> failure = new AtomicReference<>();
    private Observation current;
    private int queries;
    private boolean built;
    private boolean queryFailed;
    private boolean interrupted;

    CloudPoolClose(SQLConnectionPool pool, int queries) {
        this(pool, queries, Duration.ofSeconds(25), Duration.ofSeconds(5),
                Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().factory()));
    }

    CloudPoolClose(SQLConnectionPool pool, int queries, Duration timeout, Duration cleanup, ExecutorService executor) {
        this.pool = pool;
        this.expected = queries;
        this.timeout = timeout.toNanos();
        this.cleanup = cleanup.toNanos();
        this.executor = executor;
    }

    SQLProvider build(SQLProviderBuilder builder) throws Exception {
        long deadline = System.nanoTime() + timeout;
        var result = new CompletableFuture<AsyncResult<SQLProvider>>();
        var initialized = new CountDownLatch(1);
        var first = new AtomicBoolean(true);
        try {
            var setup = executor.submit(() -> builder.withJdbcExecutor(task -> {
                if (first.compareAndSet(true, false)) {
                    executor.execute(() -> {
                        try { task.run(); }
                        finally { initialized.countDown(); }
                    });
                } else {
                    executor.execute(task);
                }
            }).build(value -> deliver(result, value)));
            setup.get(remaining(deadline), TimeUnit.NANOSECONDS);
            SQLProvider provider = value(result, deadline);
            await(initialized, deadline);
            pool.setCheckoutLifecycle(() -> {
                Observation next = pending.getAndSet(null);
                if (next == null) {
                    var error = new IllegalStateException("Unexpected checkout");
                    record(error);
                    throw error;
                }
                return next;
            });
            built = true;
            return provider;
        } catch (InterruptedException e) {
            interrupted = true;
            throw e;
        }
    }

    QueryResult query(Consumer<Handler<AsyncResult<QueryResult>>> operation) throws Exception {
        if (!built || queryFailed || queries >= expected) throw new IllegalStateException("Unexpected query");
        begin();
        var result = new CompletableFuture<AsyncResult<QueryResult>>();
        try {
            long deadline = System.nanoTime() + timeout;
            operation.accept(reply -> deliver(result, reply));
            QueryResult page = value(result, deadline);
            await(current.done, System.nanoTime() + cleanup);
            checkFailure();
            counts(1, 0);
            queries++;
            return page;
        } catch (Exception | Error error) {
            if (error instanceof InterruptedException) interrupted = true;
            rememberQueryFailure(error);
            throw error;
        }
    }

    // The result and checkout completion may report the same exception in either order.
    private synchronized void rememberQueryFailure(Throwable error) {
        queryFailed = true;
        Throwable earlier = failure.getAndSet(error);
        if (earlier != null) record(earlier);
    }

    private void begin() throws Exception {
        checkFailure();
        current = new Observation();
        if (!pending.compareAndSet(null, current)) throw new IllegalStateException("Missing checkout");
    }

    private final class Observation implements CheckoutLifecycle {
        final CountDownLatch done = new CountDownLatch(1);
        private final AtomicBoolean entered = new AtomicBoolean();
        private final AtomicBoolean completed = new AtomicBoolean();
        private volatile boolean returned;

        @Override public void inScope(Runnable callback) {
            if (!entered.compareAndSet(false, true)) {
                record(new IllegalStateException("Repeated checkout callback"));
                return;
            }
            try { callback.run(); }
            finally { returned = true; }
        }

        @Override public void completed(Throwable error) {
            if (error != null) record(error);
            if (!returned || !completed.compareAndSet(false, true)) {
                record(new IllegalStateException("Out-of-order checkout completion"));
            }
            done.countDown();
        }
    }

    @Override public void close() throws Exception {
        var receipt = new CompletableFuture<AsyncResult<Connection>>();
        Connection lease = null;
        boolean acquiring = false;
        try {
            // The query already threw. The finally block still drains the pool and attaches independent errors.
            if (queryFailed) return;
            if (!built || queries != expected) throw new IllegalStateException("Incomplete cloud queries");
            counts(1, 0);
            begin();
            long deadline = System.nanoTime() + timeout;
            acquiring = true;
            var task = executor.submit(() -> pool.getConnection(reply -> {
                // Only a cancelled handoff can reject a single delivery. Its pool is already closed.
                if (!receipt.complete(reply) && reply.succeeded()) release(reply.result());
            }));
            task.get(remaining(deadline), TimeUnit.NANOSECONDS);
            lease = value(receipt, deadline);
            counts(0, 1);
            if (lease.isClosed()) throw new IllegalStateException("Inactive final lease");
        } catch (Throwable error) {
            remember(error);
        } finally {
            long deadline = System.nanoTime() + cleanup;
            try { pool.close(); }
            catch (Throwable error) { remember(error); }
            // Atomically take any result that won the race with timeout or interruption.
            if (acquiring && lease == null && !receipt.complete(null)) {
                AsyncResult<Connection> delivered = receipt.join();
                if (delivered.succeeded()) lease = delivered.result();
                else record(delivered.cause());
            }
            if (lease != null) release(lease);
            executor.shutdown();
            try {
                awaitShutdown(deadline);
                if (pending.get() != null) throw new IllegalStateException("Unclaimed checkout");
                counts(0, 0);
            } catch (Throwable error) {
                remember(error);
                executor.shutdownNow();
            } finally {
                if (executor.isTerminated() && pool.getAllocatedConnectionCount() == 0) pool.setCheckoutLifecycle(null);
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
        checkFailure();
    }

    private void awaitShutdown(long deadline) throws TimeoutException {
        // A lease can arrive just as the caller is interrupted. Finish cleanup within the original deadline.
        while (true) {
            try {
                if (!executor.awaitTermination(remaining(deadline), TimeUnit.NANOSECONDS)) {
                    throw new TimeoutException("JDBC executor still running");
                }
                if (current != null && pending.get() == null) await(current.done, deadline);
                return;
            } catch (InterruptedException e) {
                remember(e);
            }
        }
    }

    private void release(Connection connection) {
        try { connection.close(); }
        catch (Throwable error) { record(error); }
    }

    private void counts(int available, int allocated) {
        if (pool.getAvailableConnections().size() != available || pool.getAllocatedConnectionCount() != allocated) {
            throw new IllegalStateException("Unexpected cloud pool counts");
        }
    }

    private <T> void deliver(CompletableFuture<AsyncResult<T>> result, AsyncResult<T> reply) {
        if (!result.complete(reply)) record(new IllegalStateException("Duplicate JDBC result"));
    }

    private static <T> T value(CompletableFuture<AsyncResult<T>> result, long deadline) throws Exception {
        AsyncResult<T> reply = result.get(remaining(deadline), TimeUnit.NANOSECONDS);
        if (reply.failed()) throw asException(reply.cause());
        return reply.result();
    }

    private static long remaining(long deadline) throws TimeoutException {
        long nanos = deadline - System.nanoTime();
        if (nanos <= 0) throw new TimeoutException("Cloud JDBC deadline exceeded");
        return nanos;
    }

    private static void await(CountDownLatch done, long deadline) throws InterruptedException, TimeoutException {
        if (!done.await(remaining(deadline), TimeUnit.NANOSECONDS)) throw new TimeoutException("Missing JDBC completion");
    }

    private void remember(Throwable error) {
        if (error instanceof InterruptedException) interrupted = true;
        record(error instanceof ExecutionException && error.getCause() != null ? error.getCause() : error);
    }

    private synchronized void record(Throwable error) {
        Throwable first = failure.get();
        if (first == null) failure.set(error);
        else if (first != error) {
            for (Throwable other : first.getSuppressed()) if (other == error) return;
            first.addSuppressed(error);
        }
    }

    private void checkFailure() throws Exception {
        Throwable error = failure.getAndSet(null);
        if (error != null) throw asException(error);
    }

    private static Exception asException(Throwable error) {
        if (error instanceof Error fatal) throw fatal;
        return error instanceof Exception e ? e : new IllegalStateException(error);
    }
}
