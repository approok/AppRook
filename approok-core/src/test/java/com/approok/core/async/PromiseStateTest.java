package com.approok.core.async;

import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class PromiseStateTest {
    static void pending(Future<?> future) {
        assertFalse(future.isComplated());
        assertFalse(future.succeeded());
        assertFalse(future.failed());
        assertFalse(future.isFailed());
        assertNull(future.cause());
        assertNull(future.result());
    }

    static void succeeded(Future<?> future, Object value) {
        assertTrue(future.isComplated());
        assertTrue(future.succeeded());
        assertFalse(future.failed());
        assertFalse(future.isFailed());
        assertNull(future.cause());
        assertSame(value, future.result());
    }

    static void failed(Future<?> future, Throwable error) {
        assertTrue(future.isComplated());
        assertFalse(future.succeeded());
        assertTrue(future.failed());
        assertTrue(future.isFailed());
        assertSame(error, future.cause());
        assertNotNull(future.cause());
        assertNull(future.result());
    }

    @Test void pendingDoesNotNotifyAndSuccessIsVisibleInsideEarlyAndLateCallbacks() {
        PromiseImpl<String> promise = Promise.promise();
        AtomicInteger callbacks = new AtomicInteger();
        pending(promise);
        promise.onComplete(ar -> {
            succeeded(promise, "ok");
            callbacks.incrementAndGet();
        });
        promise.onFailure(error -> fail("Success dispatched a failure"));
        assertEquals(0, callbacks.get());
        assertTrue(promise.tryComplete("ok"));
        promise.onComplete(ar -> {
            succeeded(promise, "ok");
            callbacks.incrementAndGet();
        });
        assertEquals(2, callbacks.get());
        assertFalse(promise.tryComplete("changed"));
        assertFalse(promise.tryFail(new Exception("late")));
        assertThrows(IllegalStateException.class, () -> promise.complete("changed"));
        assertThrows(IllegalStateException.class, () -> promise.fail("late"));
        succeeded(promise, "ok");
    }

    @Test void failurePublishesOneCauseToEarlyAndLateCallbacks() {
        PromiseImpl<String> promise = Promise.promise();
        Throwable error = new IllegalStateException("broken");
        AtomicInteger callbacks = new AtomicInteger();
        promise.onFailure(actual -> {
            failed(promise, error);
            assertSame(error, actual);
            callbacks.incrementAndGet();
        });
        promise.onSuccess(value -> fail("Failure dispatched a success"));
        assertTrue(promise.tryFail(error));
        promise.onComplete(ar -> {
            failed(promise, error);
            callbacks.incrementAndGet();
        });
        assertEquals(2, callbacks.get());
        assertFalse(promise.tryFail(new Exception("replacement")));
        assertFalse(promise.tryComplete("late"));
        assertThrows(IllegalStateException.class, promise::complete);
        assertThrows(IllegalStateException.class, () -> promise.fail(error));
        failed(promise, error);
    }

    @Test void nullSuccessAndThrowablePayloadAreNotConfusedWithFailure() {
        PromiseImpl<Object> nullResult = Promise.promise();
        AtomicInteger callbacks = new AtomicInteger();
        Listener<Object> listener = new Listener<>() {
            @Override public void onSuccess(Object value) {
                assertNull(value);
                callbacks.incrementAndGet();
            }
            @Override public void onFailure(Throwable error) { fail(error); }
        };
        nullResult.addListener(listener);
        nullResult.complete();
        nullResult.addListener(listener);
        succeeded(nullResult, null);
        assertEquals(2, callbacks.get());

        Throwable value = new Exception("a successful payload");
        PromiseImpl<Throwable> throwableResult = Promise.promise();
        throwableResult.onSuccess(actual -> { assertSame(value, actual); callbacks.incrementAndGet(); });
        throwableResult.complete(value);
        throwableResult.onSuccess(actual -> { assertSame(value, actual); callbacks.incrementAndGet(); });
        throwableResult.onFailure(error -> fail("Throwable payload is not a failed operation"));
        succeeded(throwableResult, value);
        assertEquals(4, callbacks.get());
    }

    @Test void readyFuturesAndMissingFailureCauseUseTheSameState() {
        succeeded(Future.succeededFuture("ready"), "ready");
        succeeded(Future.succeededFuture(), null);
        Throwable error = new Exception("ready failure");
        failed(Future.failedFuture(error), error);
        Future<?> noCause = Future.failedFuture((Throwable) null);
        failed(noCause, noCause.cause());
        PromiseImpl<Void> promise = Promise.promise();
        promise.tryFail((Throwable) null);
        failed(promise, promise.cause());
    }

    @Test void forwardingAPendingResultDoesNotCompleteThePromise() {
        PromiseImpl<String> source = Promise.promise();
        PromiseImpl<String> target = Promise.promise();
        target.handle(source);
        pending(target);
        source.onComplete(target::handle);
        source.complete("forwarded");
        succeeded(target, "forwarded");
    }

    @Test void throwingObserverDoesNotBlockRemainingObserversOrJoin() {
        for (boolean failure : new boolean[] {false, true}) {
            PromiseImpl<String> source = Promise.promise();
            source.onComplete(ar -> { throw new IllegalStateException("observer failure"); });
            Futures joined = Futures.join(source);
            AtomicInteger callbacks = new AtomicInteger();
            source.onComplete(ar -> callbacks.incrementAndGet());
            Throwable error = new Exception("operation failure");
            if (failure) source.fail(error);
            else source.complete("ok");
            assertEquals(1, callbacks.get());
            if (failure) failed(joined, error);
            else succeeded(joined, "ok");
        }
    }

    @Test void legacyListenerCollectionNotifiesOnceAndReleasesCallbacks() {
        PromiseImpl<String> promise = Promise.promise();
        AtomicInteger callbacks = new AtomicInteger();
        promise.getListeners().add(new Listener<>() {
            @Override public void onSuccess(String value) { callbacks.incrementAndGet(); }
            @Override public void onFailure(Throwable error) { fail(error); }
        });
        promise.onComplete(ar -> callbacks.incrementAndGet());
        promise.complete("ok");
        assertEquals(2, callbacks.get());
        assertTrue(promise.getListeners().isEmpty());
        promise.onComplete(ar -> callbacks.incrementAndGet());
        assertEquals(3, callbacks.get());
    }

    @SuppressWarnings("deprecation")
    @Test void legacyFailureSetterCannotCreateAnIndependentFlagOrResetTheOutcome() {
        PromiseImpl<Void> promise = Promise.promise();
        promise.setFailed(false);
        pending(promise);
        promise.setFailed(true);
        failed(promise, promise.cause());
        assertThrows(IllegalStateException.class, () -> promise.setFailed(false));
        assertDoesNotThrow(() -> promise.setFailed(true));
        SucceededFuture<Void> successful = Future.succeededFuture();
        assertThrows(IllegalStateException.class, () -> successful.setFailed(true));
        succeeded(successful, null);
    }

    @Test void racingCompletionAndListenerRegistrationHaveOneWinner() throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(3);
        try {
            for (int iteration = 0; iteration < 200; iteration++) {
                PromiseImpl<String> promise = Promise.promise();
                Throwable error = new Exception("race");
                CountDownLatch start = new CountDownLatch(1);
                AtomicInteger callbacks = new AtomicInteger();
                promise.onComplete(ar -> callbacks.incrementAndGet());
                var success = executor.submit(() -> { start.await(); return promise.tryComplete("ok"); });
                var failure = executor.submit(() -> { start.await(); return promise.tryFail(error); });
                var registration = executor.submit(() -> {
                    start.await();
                    promise.onComplete(ar -> callbacks.incrementAndGet());
                    return null;
                });
                start.countDown();
                boolean wonSuccess = success.get(5, TimeUnit.SECONDS);
                boolean wonFailure = failure.get(5, TimeUnit.SECONDS);
                registration.get(5, TimeUnit.SECONDS);
                assertNotEquals(wonSuccess, wonFailure);
                assertEquals(2, callbacks.get());
                if (wonSuccess) succeeded(promise, "ok");
                else failed(promise, error);
            }
        } finally {
            executor.shutdownNow();
        }
    }
}
