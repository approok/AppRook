package com.approok.core.socket.tcp;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Phaser;

import io.netty.buffer.ByteBuf;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

class TcpMemoryBudgetGrowthTest {
    @Test
    void concurrentGrowthKeepsBothRequiredBytesAndTheDiscoveryReserve() throws Exception {
        var budget = new TcpMemoryBudget(new TcpMemoryBudget.Settings(
                TcpMemoryBudget.Mode.SIMPLE, 65L, 16L, null, null, null));
        var first = new EmbeddedChannel();
        var second = new EmbeddedChannel();
        var discovery = new EmbeddedChannel();
        try (var workers = Executors.newFixedThreadPool(2)) {
            for (int round = 0; round < 128; round++) {
                try (var left = budget.begin(first, false);
                     var right = budget.begin(second, false);
                     var membership = budget.begin(discovery, true)) {
                    ByteBuf a = left.ensureCapacity(null, 16, 32);
                    ByteBuf b = null;
                    try {
                        b = right.ensureCapacity(null, 16, 32);
                        assertEquals(32, budget.usedBytes());
                        // Either side may double to 32. The other still has room for exactly 17.
                        var start = new Phaser(2);
                        var results = workers.invokeAll(List.of(
                                grow(start, left, a), grow(start, right, b)));
                        int leftCapacity = results.get(0).get();
                        int rightCapacity = results.get(1).get();
                        assertTrue(leftCapacity >= 17 && rightCapacity >= 17);
                        assertEquals(leftCapacity + rightCapacity, budget.usedBytes());
                        assertTrue(budget.usedBytes() <= 49);
                        assertFalse(budget.discoveryOverloaded());
                        membership.growTo(16);
                        assertEquals(leftCapacity + rightCapacity + 16, budget.usedBytes());
                    } finally {
                        a.release();
                        if (b != null) b.release();
                    }
                }
                assertEquals(0, budget.usedBytes());
                assertFalse(budget.overloaded());
            }
        } finally {
            first.finishAndReleaseAll();
            second.finishAndReleaseAll();
            discovery.finishAndReleaseAll();
        }
    }

    private static Callable<Integer> grow(Phaser start, TcpMemoryBudget.Reservation reservation, ByteBuf buffer) {
        return () -> {
            start.awaitAdvanceInterruptibly(start.arrive(), 5, SECONDS);
            return reservation.ensureCapacity(buffer, 17, 32).capacity();
        };
    }
}
