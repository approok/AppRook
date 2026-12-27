package com.approok.core.threading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class AppRookThreadFactoryTest {

    @Test
    void sharesOneSequenceAcrossOverloadsAndLegacyReferences() {
        AppRookThreadFactory factory = new AppRookThreadFactory();
        WiThreadFactory legacyView = factory;
        AppRookThread first = factory.newThread(() -> {});
        AppRookThread second = assertInstanceOf(AppRookThread.class,
                legacyView.newThread(new LegacyTask(), "payload"));
        AppRookThread third = assertInstanceOf(AppRookThread.class, legacyView.newThread(null));

        assertEquals("wi-thread-0", first.getName());
        assertEquals("wi-thread-1", second.getName());
        assertEquals("wi-thread-2", third.getName());
        assertEquals("wi-thread-0", new AppRookThreadFactory().newThread(null).getName());
        for (AppRookThread worker : new AppRookThread[] { first, second, third }) {
            assertEquals(Thread.State.NEW, worker.getState());
            assertTrue(worker.isWorker());
            assertFalse(worker.isDaemon());
        }
    }

    @Test
    void attachesTheOriginalReferenceBeforeStartingTheWorker() throws InterruptedException {
        Object payload = new Object();
        AtomicReference<Object> received = new AtomicReference<>();
        AppRookRunnable<Object> task = new AppRookRunnable<>() {
            @Override
            public void run() {
                received.set(getData());
            }
        };
        assertNull(task.getData());

        AppRookThread thread = new AppRookThreadFactory("report-").newThread(task, payload);
        assertEquals("report-0", thread.getName());
        assertSame(payload, task.getData());
        assertNull(received.get());
        thread.start();
        assertTrue(thread.join(Duration.ofSeconds(5)));
        assertSame(payload, received.get());
    }

    @Test
    void sharesTheTypedPayloadWithLegacyCallers() {
        AppRookRunnable<String> task = new AppRookRunnable<>("initial") {
            @Override
            public void run() {}
        };
        WiRunnable<String> legacyView = task;
        assertEquals("initial", legacyView.getData());
        legacyView.setData("replacement");
        assertEquals("replacement", task.getData());
        task.setData(null);
        assertNull(legacyView.getData());
    }

    @Test
    void respectsLegacyPayloadOverridesAndAllowsNullReplacement() {
        LegacyTask task = new LegacyTask();
        Object payload = new Object();
        AppRookThread thread = new AppRookThread(task, "direct", payload, false);
        assertEquals(1, task.assignments);
        assertSame(payload, task.getData());
        assertFalse(thread.isWorker());
        assertFalse(thread.isDaemon());

        AppRookThread worker = new AppRookThreadFactory(null).newThread(task, null);
        assertEquals("null0", worker.getName());
        assertEquals(2, task.assignments);
        assertNull(task.getData());
    }

    @Test
    void inheritsDaemonStatusOnlyWhenNoWorkerFlagIsSupplied() throws InterruptedException {
        AtomicReference<AppRookThread> inherited = new AtomicReference<>();
        AtomicReference<AppRookThread> explicit = new AtomicReference<>();
        Thread parent = Thread.ofPlatform().daemon().start(() -> {
            inherited.set(new AppRookThread(null, "inherited"));
            explicit.set(new AppRookThread(null, "explicit", true));
        });
        assertTrue(parent.join(Duration.ofSeconds(5)));

        WiThread child = inherited.get();
        assertFalse(child.isWorker());
        assertTrue(child.isDaemon());
        child.setWorker(true);
        assertTrue(child.isWorker());
        assertTrue(child.isDaemon());
        assertTrue(explicit.get().isWorker());
        assertFalse(explicit.get().isDaemon());
    }

    @Test
    void rejectsNullNamesAndConsumesASequenceNumberForANullPayloadTask() {
        assertThrows(NullPointerException.class, () -> new AppRookThread(null, null));
        AppRookThreadFactory factory = new AppRookThreadFactory("task-");
        assertThrows(NullPointerException.class, () -> factory.newThread(null, "data"));
        assertEquals("task-1", factory.newThread(null).getName());
    }

    @Test
    void legacyFactoryOverridesKeepTheirThreadReturnTypeAndAcceptNewTasks() {
        WiThreadFactory factory = new WiThreadFactory() {
            @Override
            public Thread newThread(Runnable task) {
                return super.newThread(task);
            }

            @Override
            public Thread newThread(WiRunnable<Object> task, Object data) {
                return super.newThread(task, data);
            }
        };
        AppRookRunnable<Object> task = new AppRookRunnable<>() {
            @Override
            public void run() {}
        };
        Thread first = factory.newThread(task);
        Thread second = factory.newThread(task, "legacy");
        assertEquals(WiThread.class, first.getClass());
        assertEquals(WiThread.class, second.getClass());
        assertEquals("wi-thread-0", first.getName());
        assertEquals("wi-thread-1", second.getName());
        assertEquals("legacy", task.getData());
    }

    private static class LegacyTask extends WiRunnable<Object> {
        int assignments;

        @Override
        public void setData(Object data) {
            assignments++;
            super.setData(data);
        }

        @Override
        public void run() {}
    }
}
