package com.approok.core.async;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static com.approok.core.async.PromiseStateTest.*;
import static org.junit.jupiter.api.Assertions.*;

class FuturesStateTest {
    @Test void joinKeepsPartialErrorsPrivateUntilEveryInputFinishes() {
        PromiseImpl<String> first = Promise.promise();
        PromiseImpl<String> second = Promise.promise();
        Throwable error = new Exception("first");
        Futures joined = Futures.join(first, second);
        AtomicInteger callbacks = new AtomicInteger();
        joined.onComplete(ar -> callbacks.incrementAndGet());
        pending(joined);
        first.fail(error);
        pending(joined);
        assertSame(error, joined.causes().get(0));
        assertNull(joined.causes().get(1));
        assertEquals(0, callbacks.get());
        second.complete("second");
        failed(joined, error);
        assertEquals(1, callbacks.get());
    }

    @Test void joinAllSuccessWaitsAndNullCompletionIsSuccess() {
        PromiseImpl<Void> first = Promise.promise();
        PromiseImpl<Void> second = Promise.promise();
        Futures joined = Futures.join(first, second);
        first.complete();
        pending(joined);
        second.complete();
        succeeded(joined, null);
        assertEquals(2, joined.causes().size());
        assertTrue(joined.causes().stream().allMatch(cause -> cause == null));
    }

    @Test void joinAcceptsAlreadyCompletedInputsAndPlainFutureImplementations() {
        FutureImpl<String> plain = new FutureImpl<>();
        Futures joined = Futures.join(Future.succeededFuture("first"), plain);
        pending(joined);
        plain.tryComplete("last");
        succeeded(joined, "last");
        Throwable error = new Exception("ready failure");
        failed(Futures.join(Future.failedFuture(error), Future.succeededFuture()), error);
    }

    @Test void duplicateInputsRetainEachIndexAndCausesAreImmutableSnapshots() {
        PromiseImpl<Void> input = Promise.promise();
        Futures joined = Futures.join(input, input);
        List<Throwable> before = joined.causes();
        Throwable error = new Exception("duplicate");
        input.fail(error);
        failed(joined, error);
        assertEquals(List.of(error, error), joined.causes());
        assertNull(before.get(0));
        assertThrows(UnsupportedOperationException.class, () -> joined.causes().set(0, null));
    }

    @Test void callerCannotChangeTheInputArrayAfterJoin() {
        PromiseImpl<Void> original = Promise.promise();
        Future<?>[] inputs = {original};
        Futures joined = Futures.join(inputs);
        inputs[0] = Future.succeededFuture();
        pending(joined);
        original.complete();
        succeeded(joined, null);
    }

    @Test void lazyHandlersStartOnlyOnceAndThrownErrorsBecomeFailures() {
        AtomicInteger starts = new AtomicInteger();
        Future<String> lazy = Future.future(promise -> starts.incrementAndGet());
        Futures first = Futures.join(lazy, lazy);
        Futures second = Futures.join(lazy);
        assertEquals(1, starts.get());
        pending(first);
        pending(second);
        lazy.tryComplete("done");
        succeeded(first, "done");
        succeeded(second, "done");

        Throwable error = new IllegalArgumentException("handler failed");
        Future<?> throwing = Future.future(promise -> { throw (IllegalArgumentException) error; });
        failed(Futures.join(throwing), error);
    }

    @Test void allFailsEarlyButDoesNotNotifyAgainWhenOtherInputsFinish() {
        PromiseImpl<String> first = Promise.promise();
        PromiseImpl<String> second = Promise.promise();
        Futures all = Futures.all(first, second);
        AtomicInteger callbacks = new AtomicInteger();
        all.onComplete(ar -> callbacks.incrementAndGet());
        Throwable error = new Exception("first");
        first.fail(error);
        failed(all, error);
        second.complete("late");
        failed(all, error);
        assertEquals(1, callbacks.get());
        succeeded(Futures.all(Future.succeededFuture(), Future.succeededFuture("last")), "last");
    }

    @Test void anyStaysPendingAfterFailureAndCanStillSucceed() {
        PromiseImpl<String> first = Promise.promise();
        PromiseImpl<String> second = Promise.promise();
        Futures any = Futures.any(first, second);
        first.fail("first");
        pending(any);
        second.complete("winner");
        succeeded(any, "winner");
        assertNotNull(any.causes().get(0));
        Throwable error = new Exception("all failed");
        failed(Futures.any(Future.failedFuture(error), Future.failedFuture("second")), error);
    }

    @Test void emptyAggregatesSucceedAndHaveNoCauses() {
        for (Futures result : List.of(Futures.join(), Futures.all(), Futures.any())) {
            succeeded(result, null);
            assertTrue(result.causes().isEmpty());
        }
    }

    @Test void nullInputsAreRejectedBeforeDeferredWorkStarts() {
        AtomicInteger starts = new AtomicInteger();
        Future<Void> lazy = Future.future(promise -> starts.incrementAndGet());
        assertThrows(NullPointerException.class, () -> Futures.join(lazy, null));
        assertEquals(0, starts.get());
    }

    @Test void concurrentJoinCannotLoseFailuresOrCompleteTwice() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(8);
        try {
            for (int iteration = 0; iteration < 100; iteration++) {
                PromiseImpl<?>[] inputs = new PromiseImpl<?>[8];
                for (int i = 0; i < inputs.length; i++) inputs[i] = Promise.promise();
                Futures joined = Futures.join(inputs);
                AtomicInteger callbacks = new AtomicInteger();
                joined.onComplete(ar -> callbacks.incrementAndGet());
                CountDownLatch start = new CountDownLatch(1);
                java.util.List<java.util.concurrent.Future<?>> tasks = new java.util.ArrayList<>();
                for (int i = 0; i < inputs.length; i++) {
                    int index = i;
                    tasks.add(executor.submit(() -> {
                        start.await();
                        if ((index & 1) == 0) inputs[index].fail("failure-" + index);
                        else inputs[index].complete();
                        return null;
                    }));
                }
                start.countDown();
                for (var task : tasks) task.get(5, TimeUnit.SECONDS);
                failed(joined, joined.cause());
                assertEquals(1, callbacks.get());
                for (int i = 0; i < inputs.length; i++) {
                    assertSame(inputs[i].cause(), joined.causes().get(i));
                }
            }
        } finally {
            executor.shutdownNow();
        }
    }
}
