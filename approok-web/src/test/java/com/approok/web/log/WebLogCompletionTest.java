package com.approok.web.log;

import com.approok.core.async.*;
import com.approok.core.worker.QueueWorkerExecution;
import org.junit.jupiter.api.Test;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class WebLogCompletionTest {
    static class Execution extends QueueWorkerExecution<WebLogRequestQueueEntry> {
        AtomicInteger releases = new AtomicInteger();
        Execution() { setQueueEntry(new WebLogRequestQueueEntry()); }
        @Override public void release() { releases.incrementAndGet(); }
    }

    @Test void transportFailureSettlesPromiseAndRemovesHandlerEvenIfObserverThrows() {
        Execution entry = new Execution();
        Promise<Void> promise = Promise.promise();
        Map<String, Promise<Void>> handlers = new ConcurrentHashMap<>();
        handlers.put(entry.getQueueEntry().getId(), promise);
        promise.onFailure(error -> { throw new IllegalStateException("observer"); });
        AtomicInteger cleanups = new AtomicInteger();
        Handler<Throwable> complete = WebLogOutputProvider.completionFor(handlers, entry, cleanups::incrementAndGet);
        Throwable failure = new IllegalStateException("request failed");
        assertDoesNotThrow(() -> complete.handle(failure));
        assertDoesNotThrow(() -> complete.handle(null));
        assertSame(failure, promise.cause()); assertTrue(promise.failed());
        assertTrue(handlers.isEmpty()); assertEquals(1, entry.releases.get());
        assertEquals(1, cleanups.get());
    }

    @Test void responseCloseAndExceptionRaceCompletesAndReleasesExactlyOnce() throws Exception {
        ExecutorService workers = Executors.newFixedThreadPool(3);
        try {
            for (int iteration = 0; iteration < 40; iteration++) {
                Execution entry = new Execution();
                Promise<Void> promise = Promise.promise();
                Map<String, Promise<Void>> handlers = new ConcurrentHashMap<>();
                handlers.put(entry.getQueueEntry().getId(), promise);
                AtomicInteger calls = new AtomicInteger(); promise.onComplete(ignored -> calls.incrementAndGet());
                Handler<Throwable> complete = WebLogOutputProvider.completionFor(handlers, entry);
                CyclicBarrier barrier = new CyclicBarrier(3);
                for (java.util.concurrent.Future<Void> task : workers.invokeAll(java.util.List.<Callable<Void>>of(
                        () -> { barrier.await(); complete.handle(null); return null; },
                        () -> { barrier.await(); complete.handle(new IllegalStateException("closed")); return null; },
                        () -> { barrier.await(); complete.handle(new IllegalStateException("failed")); return null; }))) task.get();
                assertTrue(promise.isComplated()); assertEquals(1, calls.get());
                assertEquals(promise.cause() != null, promise.failed());
                assertTrue(handlers.isEmpty()); assertEquals(1, entry.releases.get());
            }
        } finally { workers.shutdownNow(); }
    }

    @Test void alreadyRemovedRequestStillReleasesItsExecutionOnce() {
        Execution entry = new Execution();
        Handler<Throwable> complete = WebLogOutputProvider.completionFor(new ConcurrentHashMap<>(), entry);
        complete.handle(null); complete.handle(new IllegalStateException("late"));
        assertEquals(1, entry.releases.get());
    }
}
