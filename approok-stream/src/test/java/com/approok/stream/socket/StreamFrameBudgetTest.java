package com.approok.stream.socket;

import static org.junit.jupiter.api.Assertions.*;

import com.approok.core.socket.tcp.TcpMemoryBudget;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import org.junit.jupiter.api.Test;

class StreamFrameBudgetTest {
    @Test void streamSharesTheDataBudgetAndCannotExhaustTheDiscoveryReserve() {
        var budget = new TcpMemoryBudget(new TcpMemoryBudget.Settings(null, 32L, 8L, null, null, null));
        var node = new EmbeddedChannel();
        var stream = new EmbeddedChannel(new StreamFrameDecoder(64, budget));
        try (var other = budget.begin(node, false)) {
            other.growTo(20);
            stream.writeInbound(Unpooled.buffer().writeZero(4));
            assertTrue(budget.overloaded());
            var extra = Unpooled.buffer().writeZero(1);
            assertThrows(TooLongFrameException.class, () -> stream.writeInbound(extra));
            assertEquals(0, extra.refCnt());
            assertFalse(budget.overloaded());
            assertFalse(stream.isActive());
        } finally {
            stream.finishAndReleaseAll();
            node.finishAndReleaseAll();
        }
    }
}
