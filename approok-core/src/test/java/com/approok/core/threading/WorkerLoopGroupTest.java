package com.approok.core.threading;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class WorkerLoopGroupTest {
    @Test
    void usesTheSuppliedFactoryForNettyThreads() throws Exception {
        assertThread(new WiThreadFactory("custom-loop-"), "custom-loop-", WiThread.class);
    }

    @Test
    void usesTheDefaultFactoryWhenNoneIsSupplied() throws Exception {
        assertThread(null, "wi-thread-", AppRookThread.class);
    }

    private static void assertThread(WiThreadFactory factory, String expectedPrefix,
            Class<? extends WiThread> expectedType) throws Exception {
        WiRunnable<Object> task = new WiRunnable<>() {
            @Override
            public void run() {
            }
        };
        WorkerLoopGroup group = new WorkerLoopGroup(factory, 0, task);
        try {
            assertSame(factory, group.getWiThreadFactory());
            assertSame(task, group.getRunnable());
            var thread = group.getEventLoopGroup().submit(Thread::currentThread).get(5, TimeUnit.SECONDS);
            assertEquals(expectedType, thread.getClass());
            assertTrue(thread.getName().startsWith(expectedPrefix), thread.getName());
        } finally {
            group.getEventLoopGroup().shutdownGracefully(0, 5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
        }
    }
}
