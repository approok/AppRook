package com.approok.core;

import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import io.netty.channel.EventLoop;
import io.netty.channel.IoEventLoop;
import io.netty.channel.IoHandlerFactory;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SingleThreadIoEventLoop;
import io.netty.channel.nio.NioIoHandler;
import io.netty.util.concurrent.RejectedExecutionHandlers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class ContextRetryTest {
    private Context context;
    private EventLoop loop;

    @BeforeEach void open() {
        WiLabsConfig config = new WiLabsConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        context = new Context(config) {};
        loop = context.getContextEventLoopGroup().next();
    }

    @AfterEach void close() throws Exception {
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).get(5, SECONDS);
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).get(5, SECONDS);
    }

    @Test @SuppressWarnings("deprecation")
    void invalidInputDoesNotRegisterOrRunAnything() throws Exception {
        var calls = new AtomicInteger();
        var task = new RetryTask<String>() {
            @Override public void run() {
                calls.incrementAndGet();
                complete("unexpected");
            }
        };
        var legacy = new WiRetry<String>() {
            @Override public void run() {
                calls.incrementAndGet();
                complete("unexpected");
            }

            @Override public void onComplate(Handler<AsyncResult<String>> handler) {
                calls.incrementAndGet();
                super.onComplate(handler);
            }
        };
        Handler<AsyncResult<String>> done = result -> calls.incrementAndGet();
        Handler<RetryAttempt<String>> async = attempt -> {
            calls.incrementAndGet();
            attempt.complete("unexpected");
        };

        for (int invalid : new int[] {0, -1}) {
            assertThrows(IllegalArgumentException.class, () -> context.retry(task, done, invalid, 1));
            assertThrows(IllegalArgumentException.class, () -> context.retry(legacy, done, invalid, 1));
            assertThrows(IllegalArgumentException.class, () -> context.retryAsync(async, done, invalid, 1, 1));
            assertThrows(IllegalArgumentException.class, () -> context.retry(task, done, 1, invalid));
            assertThrows(IllegalArgumentException.class, () -> context.retry(legacy, done, 1, invalid));
            assertThrows(IllegalArgumentException.class, () -> context.retryAsync(async, done, 1, invalid, 1));
            assertThrows(IllegalArgumentException.class, () -> context.retryAsync(async, done, 1, 1, invalid));
        }
        assertThrows(NullPointerException.class, () -> context.retry((RetryTask<String>) null, done, 1, 1));
        assertThrows(NullPointerException.class, () -> context.retry(null, done, 1, 1));
        assertThrows(NullPointerException.class, () -> context.retryAsync(null, done, 1, 1, 1));
        long id = context.timer(ignored -> {}, 1000);
        context.cancel(id);
        assertEquals(0, id);
        loop.schedule(() -> {}, 20, MILLISECONDS).get(5, SECONDS);
        assertEquals(0, calls.get());
    }

    @Test @SuppressWarnings("deprecation")
    void legacyRegistrationStillCallsTheOverrideAndUsesTheProtectedField() throws Exception {
        var registrations = new AtomicInteger();
        var done = new CompletableFuture<AsyncResult<String>>();
        var task = new WiRetry<String>() {
            @Override public void onComplate(Handler<AsyncResult<String>> handler) {
                registrations.incrementAndGet();
                super.onComplate(handler);
            }

            @Override public void run() {
                mComplateHandler.handle(Future.succeededFuture("legacy"));
            }
        };
        context.retry(task, done::complete, 1, 1);
        assertEquals("legacy", done.get(5, SECONDS).result());
        assertEquals(1, registrations.get());
    }

    @Test void appRookRetryUsesTheExistingTaskOverloadAndCompletionHandler() throws Exception {
        var done = new CompletableFuture<AsyncResult<String>>();
        var calls = new AtomicInteger();
        var task = new AppRookRetry<String>() {
            @Override public void run() {
                if (calls.incrementAndGet() == 2) complete("ready");
            }
        };
        context.retry(task, done::complete, 2, 1);
        assertEquals("ready", done.get(5, SECONDS).result());
        assertEquals(2, calls.get());
    }

    @Test void periodicExhaustionPreservesTheLastExceptionAcrossAQuietAttempt() throws Exception {
        var done = new CompletableFuture<AsyncResult<String>>();
        var calls = new AtomicInteger();
        var first = new IllegalStateException("first");
        var last = new IllegalArgumentException("last");

        context.retry(new RetryTask<String>() {
            @Override public void run() {
                switch (calls.incrementAndGet()) {
                    case 1 -> throw first;
                    case 2 -> throw last;
                }
            }
        }, done::complete, 3, 1);

        var exhausted = assertInstanceOf(RetryExhaustedException.class, done.get(5, SECONDS).cause());
        assertEquals(3, calls.get());
        assertEquals(3, exhausted.attempts());
        assertSame(last, exhausted.getCause());
    }

    @Test void asyncSuccessOnTheNextLoopTurnCanCompleteTheFinalAttempt() throws Exception {
        var done = new CompletableFuture<AsyncResult<String>>();
        var callbacks = new AtomicInteger();
        var attempts = new AtomicInteger();
        var callbackThread = new CompletableFuture<Thread>();

        context.<String>retryAsync(attempt -> {
            attempts.incrementAndGet();
            context.runOnContext(ignored -> attempt.complete("last attempt"));
        }, result -> {
            callbacks.incrementAndGet();
            callbackThread.complete(Thread.currentThread());
            done.complete(result);
        }, 1, 1, 5000);

        assertEquals("last attempt", done.get(5, SECONDS).result());
        assertTrue(loop.inEventLoop(callbackThread.get(5, SECONDS)));
        assertEquals(1, attempts.get());
        assertEquals(1, callbacks.get());
    }

    @Test void asyncRetryWaitsForTheDecisionAndIgnoresSignalsFromOlderAttempts() throws Exception {
        var first = new CompletableFuture<RetryAttempt<String>>();
        var second = new CompletableFuture<RetryAttempt<String>>();
        var done = new CompletableFuture<AsyncResult<String>>();
        var calls = new AtomicInteger();
        var callbacks = new AtomicInteger();

        context.<String>retryAsync(attempt -> {
            if (calls.incrementAndGet() == 1) {
                first.complete(attempt);
            } else {
                second.complete(attempt);
            }
        }, result -> {
            callbacks.incrementAndGet();
            done.complete(result);
        }, 3, 1, 5000);

        var oldAttempt = first.get(5, SECONDS);
        loop.schedule(() -> {}, 20, MILLISECONDS).get(5, SECONDS);
        assertEquals(1, calls.get());
        assertFalse(done.isDone());

        oldAttempt.retry();
        oldAttempt.retry();
        var nextAttempt = second.get(5, SECONDS);
        oldAttempt.complete("stale");
        oldAttempt.fail(new IllegalStateException("stale"));
        nextAttempt.complete("fresh");
        nextAttempt.fail(new IllegalStateException("duplicate"));

        assertEquals("fresh", done.get(5, SECONDS).result());
        loop.schedule(() -> {}, 20, MILLISECONDS).get(5, SECONDS);
        assertEquals(2, calls.get());
        assertEquals(1, callbacks.get());
    }

    @Test void timeoutEndsTheOperationAndIgnoresLateResults() throws Exception {
        var started = new CompletableFuture<RetryAttempt<String>>();
        var done = new CompletableFuture<AsyncResult<String>>();
        var calls = new AtomicInteger();
        var callbacks = new AtomicInteger();

        context.<String>retryAsync(attempt -> {
            calls.incrementAndGet();
            started.complete(attempt);
        }, result -> {
            callbacks.incrementAndGet();
            done.complete(result);
        }, 3, 1, 30);

        var attempt = started.get(5, SECONDS);
        assertInstanceOf(TimeoutException.class, done.get(5, SECONDS).cause());
        attempt.complete("too late");
        attempt.retry();
        loop.schedule(() -> {}, 20, MILLISECONDS).get(5, SECONDS);
        assertEquals(1, calls.get());
        assertEquals(1, callbacks.get());
    }

    @Test void offLoopSignalAfterTheDeadlineTimesOutEvenBeforeTheTimerRuns() throws Exception {
        assertSignalAcrossDeadline(false);
    }

    @Test void offLoopSignalBeforeTheDeadlineSurvivesDelayedDelivery() throws Exception {
        assertSignalAcrossDeadline(true);
    }

    private void assertSignalAcrossDeadline(boolean signalEarly) throws Exception {
        long timeoutMillis = 1000;
        var parked = new CompletableFuture<RetryAttempt<String>>();
        var release = new CompletableFuture<Void>();
        var done = new CompletableFuture<AsyncResult<String>>();

        context.<String>retryAsync(attempt -> loop.execute(() -> {
            parked.complete(attempt);
            release.join();
        }), done::complete, 1, 1, timeoutMillis);

        try {
            var attempt = parked.get(5, SECONDS);
            if (signalEarly) {
                attempt.complete("ready");
            }
            Thread.sleep(timeoutMillis + 10);
            if (!signalEarly) {
                attempt.complete("too late");
            }
            assertFalse(done.isDone());
        } finally {
            release.complete(null);
        }

        var result = done.get(5, SECONDS);
        if (signalEarly) {
            assertEquals("ready", result.result());
        } else {
            assertInstanceOf(TimeoutException.class, result.cause());
        }
    }

    @Test void fullLoopQueueDefersAnAcceptedSignalWithoutLosingIt() throws Exception {
        int capacity = 16;
        var original = context.getContextEventLoopGroup();
        var bounded = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory()) {
            @Override protected IoEventLoop newChild(Executor executor, IoHandlerFactory factory, Object... args) {
                return new SingleThreadIoEventLoop(this, executor, factory, new ArrayBlockingQueue<>(capacity),
                        new ArrayBlockingQueue<>(capacity), RejectedExecutionHandlers.reject()) {};
            }
        };
        context.setContextEventLoopGroup(bounded);
        loop = bounded.next();
        original.shutdownGracefully(0, 1, SECONDS).get(5, SECONDS);

        var parked = new CompletableFuture<RetryAttempt<String>>();
        var release = new CompletableFuture<Void>();
        var done = new CompletableFuture<AsyncResult<String>>();
        var callbackThread = new CompletableFuture<Thread>();
        var calls = new AtomicInteger();
        context.<String>retryAsync(attempt -> loop.execute(() -> {
            parked.complete(attempt);
            release.join();
        }), result -> {
            calls.incrementAndGet();
            callbackThread.complete(Thread.currentThread());
            done.complete(result);
        }, 1, 1, 2000);

        try {
            var attempt = parked.get(5, SECONDS);
            for (int i = 0; i < capacity; i++) {
                loop.execute(() -> {});
            }
            assertThrows(RejectedExecutionException.class, () -> loop.execute(() -> {}));
            assertDoesNotThrow(() -> attempt.complete("ready"));
            attempt.fail(new IllegalStateException("duplicate"));
            assertFalse(done.isDone());
        } finally {
            release.complete(null);
        }

        assertEquals("ready", done.get(5, SECONDS).result());
        assertTrue(loop.inEventLoop(callbackThread.get(5, SECONDS)));
        loop.submit(() -> {}).get(5, SECONDS);
        assertEquals(1, calls.get());
    }

    @Test void loopShutdownDiscardsARetryWaitingForItsFirstAttempt() throws Exception {
        assertLoopShutdownDiscardsRetry(30_000, false);
    }

    @Test void loopShutdownDiscardsAnActiveAttemptAndSuppressesItsLateResult() throws Exception {
        assertLoopShutdownDiscardsRetry(1, true);
    }

    private void assertLoopShutdownDiscardsRetry(long delayMillis, boolean activeAttempt) throws Exception {
        var started = new CompletableFuture<RetryAttempt<String>>();
        var callbacks = new AtomicInteger();
        long id = context.<String>retryAsync(started::complete, ignored -> callbacks.incrementAndGet(),
                2, delayMillis, 30_000);
        var attempt = activeAttempt ? started.get(5, SECONDS) : null;
        loop.submit(() -> {}).get(5, SECONDS);

        var schedulesField = Context.class.getDeclaredField("mSchedulies");
        schedulesField.setAccessible(true);
        Map<?, ?> schedules = (Map<?, ?>) schedulesField.get(context);
        assertTrue(schedules.containsKey(id));

        var listenersDone = new CompletableFuture<Void>();
        loop.terminationFuture().addListener(ignored -> listenersDone.complete(null));
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).get(5, SECONDS);
        listenersDone.get(5, SECONDS);

        assertFalse(schedules.containsKey(id));
        if (attempt != null) {
            attempt.complete("after shutdown");
        } else {
            assertFalse(started.isDone());
        }
        assertEquals(0, callbacks.get());
    }

    @Test void cancellationSuppressesAQueuedDecisionAndLateSignals() throws Exception {
        var started = new CompletableFuture<RetryAttempt<String>>();
        var callbacks = new AtomicInteger();
        long id = context.<String>retryAsync(started::complete, result -> callbacks.incrementAndGet(), 2, 1, 30_000);
        var attempt = started.get(5, SECONDS);

        loop.submit(() -> {
            attempt.complete("queued");
            context.cancel(id);
        }).get(5, SECONDS);
        attempt.fail(new IllegalStateException("late"));
        attempt.retry();
        loop.submit(() -> {}).get(5, SECONDS);
        assertEquals(0, callbacks.get());
    }

    @Test void cancellingBeforeTheFirstAttemptSuppressesWork() throws Exception {
        var calls = new AtomicInteger();
        loop.submit(() -> {
            long id = context.retryAsync(attempt -> calls.incrementAndGet(),
                    result -> calls.incrementAndGet(), 1, 1, 5);
            context.cancel(id);
        }).get(5, SECONDS);
        loop.schedule(() -> {}, 20, MILLISECONDS).get(5, SECONDS);
        assertEquals(0, calls.get());
    }

    @Test void explicitAsyncFailureStopsRetryingAndPreservesItsCause() throws Exception {
        var done = new CompletableFuture<AsyncResult<String>>();
        var calls = new AtomicInteger();
        var cause = new IllegalStateException("terminal");

        context.<String>retryAsync(attempt -> {
            calls.incrementAndGet();
            attempt.fail(cause);
            throw new IllegalArgumentException("after signalling");
        }, done::complete, 3, 1, 5000);

        assertSame(cause, done.get(5, SECONDS).cause());
        assertEquals(1, calls.get());
    }

    @Test void asyncExhaustionPreservesTheLastThrownCauseAndAttemptCount() throws Exception {
        var done = new CompletableFuture<AsyncResult<String>>();
        var calls = new AtomicInteger();
        var cause = new IllegalStateException("transient");

        context.<String>retryAsync(attempt -> {
            if (calls.incrementAndGet() == 1) {
                throw cause;
            }
            attempt.retry();
        }, done::complete, 2, 1, 5000);

        var exhausted = assertInstanceOf(RetryExhaustedException.class, done.get(5, SECONDS).cause());
        assertEquals(2, calls.get());
        assertEquals(2, exhausted.attempts());
        assertSame(cause, exhausted.getCause());
    }
}
