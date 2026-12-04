package com.approok.core;

import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import io.netty.channel.EventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class ContextSchedulingTest {
    private Context context;
    private EventLoop loop;

    @BeforeEach void open() {
        AppRookConfig config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        context = new Context(config) {};
        loop = context.getContextEventLoopGroup().next();
    }

    @AfterEach void close() throws Exception {
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).get(5, SECONDS);
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).get(5, SECONDS);
    }

    @Test void runOnContextDeliversPromiseCompletionOnTheContextLoop() throws Exception {
        Promise<String> promise = Promise.promise();
        CompletableFuture<Thread> callback = new CompletableFuture<>();
        promise.future().onComplete(result -> callback.complete(Thread.currentThread()));

        context.runOnContext(ignored -> promise.complete("done"));

        assertTrue(loop.inEventLoop(callback.get(5, SECONDS)));
        assertEquals("done", promise.future().result());
    }

    @Test void deferredFutureStartsOnceOnTheContextLoop() throws Exception {
        AtomicInteger starts = new AtomicInteger();
        var callback = new CompletableFuture<Thread>();
        Future<String> future = Future.future(promise -> {
            starts.incrementAndGet();
            promise.complete("ready");
        });
        future.onComplete(result -> callback.complete(Thread.currentThread()));

        future.tryCompleteOnContext(context);
        future.tryCompleteOnContext(context);

        assertTrue(loop.inEventLoop(callback.get(5, SECONDS)));
        loop.submit(() -> {}).get(5, SECONDS);
        assertEquals(1, starts.get());
        assertEquals("ready", future.result());
    }

    @Test void defaultTimersReuseTheContextLoopAfterCancellation() throws Exception {
        var fired = new CompletableFuture<Thread>();
        AtomicInteger cancelledCalls = new AtomicInteger();
        loop.submit(() -> {
            // The single loop cannot dispatch its timers until this task returns.
            for (int i = 0; i < 50; i++) {
                long id = context.timer(ignored -> cancelledCalls.incrementAndGet(), 0);
                context.cancel(id);
            }
            context.timer(ignored -> fired.complete(Thread.currentThread()), 0);
        }).get(5, SECONDS);

        assertTrue(loop.inEventLoop(fired.get(5, SECONDS)));
        assertEquals(0, cancelledCalls.get());
    }

    @Test void oneShotHonorsItsDeadlineAndOnlyTheCancelledIdIsSuppressed() {
        EmbeddedChannel clock = new EmbeddedChannel();
        try {
            clock.freezeTime();
            List<String> fired = new ArrayList<>();
            long cancelled = context.timer(ignored -> fired.add("cancelled"), clock.eventLoop(), 100);
            context.timer(ignored -> fired.add("due"), clock.eventLoop(), 100);
            context.cancel(cancelled);

            clock.advanceTimeBy(99, MILLISECONDS);
            clock.runScheduledPendingTasks();
            assertTrue(fired.isEmpty());
            clock.advanceTimeBy(1, MILLISECONDS);
            clock.runScheduledPendingTasks();
            assertEquals(List.of("due"), fired);
            clock.advanceTimeBy(100, MILLISECONDS);
            clock.runScheduledPendingTasks();
            assertEquals(List.of("due"), fired);
        } finally {
            clock.finishAndReleaseAll();
        }
    }

    @Test void retryReturnsTheValueFromTheSecondAttempt() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        var outcome = new CompletableFuture<AsyncResult<String>>();
        RetryTask<String> operation = new RetryTask<>() {
            @Override public void run() {
                if (attempts.incrementAndGet() == 2) complete("ready");
            }
        };
        long id = loop.submit(() -> context.retry(operation, outcome::complete, 3, 1)).get(5, SECONDS);
        try {
            AsyncResult<String> result = outcome.get(5, SECONDS);
            assertTrue(result.succeeded());
            assertEquals("ready", result.result());
            assertEquals(2, attempts.get());
        } finally {
            context.cancel(id);
        }
    }

    @Test void successOnTheLastRetryNotifiesTheCallerOnlyOnce() throws Exception {
        var outcomes = new ArrayList<AsyncResult<String>>();
        var first = new CompletableFuture<Void>();
        RetryTask<String> operation = new RetryTask<>() {
            @Override public void run() {
                complete("last attempt");
            }
        };
        long id = loop.submit(() -> context.retry(operation, result -> {
            outcomes.add(result);
            first.complete(null);
        }, 1, 1)).get(5, SECONDS);

        try {
            first.get(5, SECONDS);
            var completed = loop.submit(() -> List.copyOf(outcomes)).get(5, SECONDS);
            assertEquals(1, completed.size());
            assertTrue(completed.getFirst().succeeded());
            assertEquals("last attempt", completed.getFirst().result());
        } finally {
            context.cancel(id);
        }
    }
}
