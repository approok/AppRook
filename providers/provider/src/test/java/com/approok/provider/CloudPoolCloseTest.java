package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.sql.SQLConnectionPool;
import com.approok.provider.core.sql.SQLProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import com.approok.provider.h2.H2ConnectionOptions;

/** Exercises the real checkout and return paths with fault-injecting, in-memory JDBC. */
@Timeout(12)
class CloudPoolCloseTest {
    @ParameterizedTest
    @CsvSource({"false,2", "true,2", "false,3", "true,3"})
    void eachQueryAndTheFinalLeaseHaveTheirOwnCompletion(boolean prefill, int queries) throws Exception {
        var run = new Run(prefill, queries);
        run.execute();
        assertEquals(queries == 2 ? List.of(2, 3) : List.of(1, 2, 3), run.results);
        assertEquals(queries + 1, run.pool.completions.size());
        assertEquals(queries + 1, new HashSet<>(run.pool.observers).size());
        assertEquals(1, run.pool.installations);
        assertEquals(List.of(true), run.pool.closedAtPhysicalClose);
        assertEquals(1, run.pool.activeAtClose);
        assertEquals(1, run.passed);
        run.assertReleased();
    }

    @Test
    void zeroCountersCannotHidePhysicalCloseFailure() {
        var run = new Run(false, 2);
        run.pool.failClose = true;
        Throwable error = run.failure();
        assertTrue(contains(error, run.pool.closeFailure));
        assertEquals(List.of(true), run.pool.closedAtPhysicalClose);
        assertEquals(List.of(2, 3), run.results);
        run.assertReleased();
    }

    @ParameterizedTest
    @CsvSource({"false,2,2", "true,2,2", "true,3,1", "false,3,3", "true,3,4"})
    void successfulReplacementCannotEraseAnEarlierCleanupFailure(boolean prefill, int queries, int invalidAt) {
        var run = new Run(prefill, queries);
        run.pool.invalidateAt = invalidAt;
        run.pool.failClose = true;
        Throwable error = run.failure();
        assertTrue(contains(error, run.pool.closeFailure));
        assertEquals(List.of(false, true), run.pool.closedAtPhysicalClose);
        assertEquals(invalidAt, run.pool.observers.size(), "No subsequent checkout is allowed");
        assertEquals(invalidAt, run.pool.completions.size());
        assertEquals(Math.min(invalidAt, queries), run.results.size());
        if (invalidAt >= queries) assertEquals(3, run.results.getLast());
        run.assertReleased();
    }

    @Test
    void firstFailureRetainsTheIndependentLeaseCloseFailure() {
        var run = new Run(true, 2);
        run.pool.stopFailure = new IllegalStateException("pool close");
        run.pool.failClose = true;
        Throwable error = run.failure();
        assertSame(run.pool.stopFailure, error);
        assertEquals(1, Arrays.stream(error.getSuppressed())
                .filter(suppressed -> contains(suppressed, run.pool.closeFailure)).count());
        assertEquals(List.of(true), run.pool.closedAtPhysicalClose);
        run.assertReleased();
    }

    @ParameterizedTest
    @CsvSource({"1,missing", "2,previous", "1,duplicate", "3,missing", "3,duplicate"})
    void rejectsMissingOrMisattributedCompletions(int checkout, String fault) {
        var run = new Run(true, 2);
        run.pool.faultAt = checkout;
        run.pool.fault = fault;
        run.failure();
        assertTrue(run.pool.observers.size() >= checkout);
        run.assertReleased();
    }

    @Test
    void waitForTheFirstCompletionEvenWhenThePageIsReady() throws Exception {
        var run = new Run(false, 2);
        run.pool.faultAt = 1;
        run.pool.fault = "pause";
        try (var caller = Executors.newSingleThreadExecutor()) {
            var task = caller.submit(() -> { run.execute(); return null; });
            try {
                assertTrue(run.pool.entered.await(3, TimeUnit.SECONDS));
                assertEquals(List.of(2), run.results);
                assertFalse(task.isDone());
                assertEquals(1, run.pool.observers.size());
            } finally {
                run.pool.resume.countDown();
            }
            task.get(4, TimeUnit.SECONDS);
        }
        assertEquals(1, run.passed);
        run.assertReleased();
    }

    @Test
    void missingQueryResultCannotBeReplacedByACleanCompletion() {
        var run = new Run(false, 2);
        run.dropResult = true;
        run.failure();
        assertEquals(List.of(2), run.results);
        assertEquals(List.of(1), run.pool.completions);
        run.assertReleased();
    }

    @Test
    void aFailedQueryStopsBeforeTheNextCheckout() {
        var run = new Run(true, 2);
        run.sqlFailure = true;
        Throwable error = run.failure();
        assertNotNull(run.queryError);
        assertTrue(contains(error, run.queryError));
        assertEquals(1, run.pool.observers.size());
        run.assertReleased();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void queryAndCompletionSharingOneFailureKeepOnlyIndependentCloseErrors(boolean failClose) {
        var run = new Run(false, 2);
        var reset = new SQLException("session reset");
        run.pool.resetFailure = reset;
        if (failClose) {
            run.pool.failClose = true;
            run.pool.stopFailure = new IllegalStateException("pool close");
        }

        Throwable error = run.failure();
        assertSame(reset, run.queryError);
        assertSame(reset, run.pool.completionFailure);
        assertEquals(List.of(1), run.pool.completions);
        assertEquals(List.of(false), run.pool.closedAtPhysicalClose);
        run.assertReleased();
        assertSame(reset, error);
        assertEquals(failClose ? List.of(run.pool.closeFailure, run.pool.stopFailure) : List.of(),
                Arrays.asList(error.getSuppressed()));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectionAndInvalidConfigurationCannotCountAsFinishedPrefill(boolean reject) {
        var run = new Run(true, 2);
        if (reject) run.executor.shutdown();
        else run.builder.setSqlConnectionPool(null);
        run.failure();
        assertEquals(0, run.pool.created.get());
        assertTrue(run.pool.observers.isEmpty());
        run.assertReleased();
    }

    @ParameterizedTest
    @ValueSource(strings = {"prefill", "acquire", "handoff"})
    void deadlineIncludesSynchronousWorkAndLateConnectionsAreClosedOnce(String pause) {
        var run = new Run(true, 2);
        run.pool.pause = pause;
        run.timeout = Duration.ofMillis(500);
        run.failure();
        assertEquals(0, run.pool.entered.getCount());
        assertFalse(run.pool.waitExpired.get(), "Driver was not released by shutdown");
        assertEquals(List.of(true), run.pool.closedAtPhysicalClose);
        if (pause.equals("prefill")) assertTrue(run.pool.observers.isEmpty());
        else assertEquals(3, run.pool.completions.size());
        run.assertReleased();
    }

    @Test
    void aLateLeaseFailureIsReportedAlongsideTheTimeout() {
        var run = new Run(true, 2);
        run.pool.pause = "handoff";
        run.pool.failClose = true;
        run.timeout = Duration.ofMillis(500);
        Throwable failure = run.failure();
        assertTrue(contains(failure, run.pool.closeFailure));
        assertFalse(run.pool.waitExpired.get());
        assertEquals(List.of(true), run.pool.closedAtPhysicalClose);
        run.assertReleased();
    }

    @ParameterizedTest
    @ValueSource(strings = {"prefill", "handoff", "delivered", "completion"})
    void interruptionOnEitherSideOfDeliveryRestoresInterruptAndClosesOnce(String pause) throws Exception {
        var run = new Run(true, 2);
        if (pause.equals("completion")) {
            run.pool.faultAt = 1;
            run.pool.fault = "pause";
        } else {
            run.pool.pause = pause;
        }
        var failure = new AtomicReference<Throwable>();
        var interrupted = new AtomicBoolean();
        Thread caller = Thread.ofVirtual().start(() -> {
            try {
                run.execute();
            } catch (Throwable error) {
                failure.set(error);
                interrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        try {
            assertTrue(run.pool.entered.await(3, TimeUnit.SECONDS));
            if (pause.equals("prefill")) run.pool.assertEmpty();
            caller.interrupt();
            if (pause.equals("delivered")) run.pool.resume.countDown();
            assertTrue(caller.join(Duration.ofSeconds(5)));
        } finally {
            run.pool.resume.countDown();
            caller.interrupt();
        }
        assertNotNull(failure.get());
        assertTrue(interrupted.get());
        assertFalse(run.pool.waitExpired.get());
        assertEquals(0, run.passed);
        assertEquals(List.of(true), run.pool.closedAtPhysicalClose);
        run.assertReleased();
    }

    private static boolean contains(Throwable error, Throwable cause) {
        if (error == null) return false;
        if (error == cause || contains(error.getCause(), cause)) return true;
        return Arrays.stream(error.getSuppressed()).anyMatch(next -> contains(next, cause));
    }

    private static final class Run {
        final Pool pool;
        final int queries;
        final RecordingBuilder builder = new RecordingBuilder();
        final ExecutorService executor = Executors.newSingleThreadExecutor();
        final List<Integer> results = new CopyOnWriteArrayList<>();
        Duration timeout = Duration.ofSeconds(2);
        volatile Throwable queryError;
        boolean sqlFailure;
        boolean dropResult;
        int passed;

        Run(boolean prefill, int queries) {
            pool = new Pool(prefill);
            this.queries = queries;
            builder.setConnectionType(ConnectionType.MySQL).setSqlConnectionPool(pool);
        }

        void execute() throws Exception {
            try (var checks = new CloudPoolClose(pool, queries, timeout, Duration.ofSeconds(1), executor)) {
                SQLProvider provider = checks.build(builder);
                assertNotNull(builder.jdbc);
                assertSame(builder.jdbc, provider.getJdbcExecutor());
                assertEquals(pool.isPreInitialize() ? 1 : 0, pool.getAvailableConnections().size());
                for (int value = 4 - queries; value <= 3; value++) {
                    String sql = sqlFailure ? "SELECT unknown_column" : "SELECT " + value + " AS ID";
                    var page = checks.query(handler -> provider.executeQuery(sql, result -> {
                        if (result.succeeded()) {
                            results.add(result.result().toJsonArray().getFirst().getInteger("ID"));
                        } else {
                            queryError = result.cause();
                        }
                        if (dropResult) return;
                        // Queue delivery behind checkout completion on the same single-thread executor.
                        if (pool.resetFailure != null) executor.execute(() -> handler.handle(result));
                        else handler.handle(result);
                    }));
                    assertEquals(value, page.toJsonArray().getFirst().getInteger("ID"));
                    assertEquals(1, pool.getAvailableConnections().size());
                    assertEquals(0, pool.getAllocatedConnectionCount());
                }
            }
            passed++;
        }

        Throwable failure() {
            Throwable error = assertThrows(Exception.class, this::execute);
            assertEquals(0, passed);
            return error;
        }

        void assertReleased() {
            pool.assertEmpty();
            assertTrue(pool.stopped);
            assertFalse(pool.tracking);
            assertEquals(pool.created.get(), pool.closedAtPhysicalClose.size());
            assertTrue(executor.isTerminated());
        }
    }

    private static final class RecordingBuilder extends SQLProviderBuilder {
        Executor jdbc;

        @Override public SQLProviderBuilder withJdbcExecutor(Executor executor) {
            jdbc = executor;
            return super.withJdbcExecutor(executor);
        }
    }

    /** Only the driver boundary and notification delivery are faulted. The pool owns all leases. */
    private static final class Pool extends SQLConnectionPool {
        final AtomicInteger created = new AtomicInteger();
        final List<CheckoutLifecycle> observers = new CopyOnWriteArrayList<>();
        final List<Integer> completions = new CopyOnWriteArrayList<>();
        final List<Boolean> closedAtPhysicalClose = new CopyOnWriteArrayList<>();
        final SQLException closeFailure = new SQLException("physical close");
        final CountDownLatch entered = new CountDownLatch(1);
        final CountDownLatch resume = new CountDownLatch(1);
        final AtomicBoolean waitExpired = new AtomicBoolean();
        volatile boolean stopped;
        volatile boolean tracking;
        int activeAtClose;
        int installations;
        int invalidateAt = -1;
        int faultAt = -1;
        String fault = "";
        String pause = "";
        boolean failClose;
        SQLException resetFailure;
        volatile Throwable completionFailure;
        RuntimeException stopFailure;

        Pool(boolean prefill) {
            super(null, new H2ConnectionOptions("jdbc:h2:mem:cloud"), 1, prefill);
        }

        @Override public Connection createConnection() throws SQLException {
            Connection connection = DriverManager.getConnection("jdbc:h2:mem:cloud");
            created.incrementAndGet();
            if (pause.equals("prefill")) blockDriver();
            if (resetFailure != null) {
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                            if (method.getName().equals("clearWarnings")) throw resetFailure;
                            try { return method.invoke(connection, args); }
                            catch (InvocationTargetException e) { throw e.getCause(); }
                        });
            }
            return connection;
        }

        @Override protected boolean validateConnection(Connection connection) throws SQLException {
            if (pause.equals("acquire") && observers.size() == 3) blockDriver();
            return observers.size() != invalidateAt && super.validateConnection(connection);
        }

        @Override protected void closePhysicalConnection(Connection connection) throws SQLException {
            closedAtPhysicalClose.add(stopped);
            super.closePhysicalConnection(connection);
            if (failClose && closedAtPhysicalClose.size() == 1) throw closeFailure;
        }

        @Override public void close() {
            if (!stopped) activeAtClose = getAllocatedConnectionCount();
            stopped = true;
            super.close();
            if (!pause.equals("delivered")) resume.countDown();
            if (stopFailure != null) throw stopFailure;
        }

        @Override public void getConnection(Handler<AsyncResult<Connection>> handler) {
            super.getConnection(result -> {
                if (pause.equals("handoff")) blockDriver();
                handler.handle(result);
                if (pause.equals("delivered")) blockDriver();
            });
        }

        @Override public void setCheckoutLifecycle(Supplier<CheckoutLifecycle> factory) {
            tracking = factory != null;
            if (!tracking) {
                super.setCheckoutLifecycle(null);
                return;
            }
            installations++;
            super.setCheckoutLifecycle(() -> {
                CheckoutLifecycle delegate = factory.get();
                observers.add(delegate);
                int index = observers.size();
                return new CheckoutLifecycle() {
                    @Override public void inScope(Runnable callback) {
                        delegate.inScope(callback);
                    }

                    @Override public void completed(Throwable failure) {
                        completionFailure = failure;
                        completions.add(index);
                        if (index == faultAt) {
                            switch (fault) {
                                case "missing" -> { return; }
                                case "previous" -> { observers.getFirst().completed(failure); return; }
                                case "duplicate" -> delegate.completed(failure);
                                case "pause" -> blockDriver();
                                default -> throw new AssertionError(fault);
                            }
                        }
                        delegate.completed(failure);
                    }
                };
            });
        }

        // A JDBC call may ignore cancellation. Only releasing the driver proves that work ended.
        void blockDriver() {
            entered.countDown();
            boolean interrupted = false;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
            try {
                while (true) {
                    try {
                        if (!resume.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) waitExpired.set(true);
                        return;
                    } catch (InterruptedException ignored) {
                        interrupted = true;
                    }
                }
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }

        void assertEmpty() {
            assertEquals(0, getAllocatedConnectionCount());
            assertTrue(getAvailableConnections().isEmpty());
        }
    }
}
