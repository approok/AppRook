package com.approok.core.threading;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class WorkerLoopGroupTest {
    @Test
    void usesTheSuppliedFactoryForNettyThreads() throws Exception {
        assertThreadPrefix(new WiThreadFactory("custom-loop-"), "custom-loop-");
    }

    @Test
    void usesTheDefaultFactoryWhenNoneIsSupplied() throws Exception {
        assertThreadPrefix(null, "wi-thread-");
    }

    private static void assertThreadPrefix(WiThreadFactory factory, String expectedPrefix) throws Exception {
        WiRunnable<Object> task = new WiRunnable<>() {
            @Override
            public void run() {
            }
        };
        WorkerLoopGroup group = new WorkerLoopGroup(factory, 0, task);
        try {
            String threadName = group.getEventLoopGroup()
                    .submit(() -> Thread.currentThread().getName())
                    .get(5, TimeUnit.SECONDS);
            assertTrue(threadName.startsWith(expectedPrefix), threadName);
        } finally {
            group.getEventLoopGroup().shutdownGracefully(0, 5, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
        }
    }
}
