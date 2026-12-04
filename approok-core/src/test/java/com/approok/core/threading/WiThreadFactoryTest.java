package com.approok.core.threading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class WiThreadFactoryTest {
    @Test
    void createsNamedNonDaemonWorkersInSequence() {
        WiThreadFactory factory = new WiThreadFactory();
        WiThread first = assertInstanceOf(WiThread.class, factory.newThread(() -> {}));
        Thread second = factory.newThread(() -> {});

        assertEquals("wi-thread-0", first.getName());
        assertEquals("wi-thread-1", second.getName());
        assertTrue(first.isWorker());
        assertFalse(first.isDaemon());
    }

    @Test
    void attachesThePayloadBeforeTheThreadStarts() {
        WiRunnable<Object> task = new WiRunnable<>() {
            @Override
            public void run() {
            }
        };
        Object payload = new Object();

        Thread thread = new WiThreadFactory("payload-").newThread(task, payload);

        assertEquals("payload-0", thread.getName());
        assertEquals(Thread.State.NEW, thread.getState());
        assertSame(payload, task.getData());
    }
}
