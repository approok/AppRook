package com.approok.core.socket.tcp;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.message.Message;
import com.approok.core.socket.tcp.TcpMemoryBudget.Mode;
import com.approok.core.socket.tcp.TcpMemoryBudget.Settings;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import org.junit.jupiter.api.Test;

class TcpMemoryBudgetTest {
    private static Settings settings(Mode mode) {
        return new Settings(mode, 64L, 16L, 40L, 75, 90);
    }

    @Test void settingsAreFiniteAndRetainedInRuntimeJson() {
        var config = AppRookConfig.of(new JsonObject().put("tcpMemory", new JsonObject()
                .put("mode", "ADVANCED").put("totalBytes", 64).put("reservedBytes", 16)
                .put("connectionBytes", 40).put("pressurePercent", 75).put("criticalPercent", 90)));
        assertEquals(settings(Mode.ADVANCED), config.getTcpMemory());
        assertEquals(Mode.SIMPLE, AppRookConfig.defaultConfig().getTcpMemory().mode());
        assertThrows(IllegalArgumentException.class, () -> new Settings(null, 0L, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new Settings(null, 64L, 64L, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new Settings(null, 64L, 1L, null, 95, 95));
        assertThrows(RuntimeException.class, () -> AppRookConfig.of(new JsonObject()
                .put("tcpMemory", new JsonObject().put("mode", "NO_LIMIT"))));
    }

    @Test void dataCannotConsumeMembershipReserveAndClosingReclaimsPartialBodies() {
        var budget = new TcpMemoryBudget(settings(Mode.SIMPLE));
        var first = new EmbeddedChannel(new TCPFrameDecoder(64, budget, false));
        var second = new EmbeddedChannel(new TCPFrameDecoder(64, budget, false));
        var discovery = new EmbeddedChannel(new TCPFrameDecoder(64, budget, true));
        try {
            assertFalse(first.writeInbound(Unpooled.buffer().writeZero(48)));
            first.runPendingTasks();
            assertTrue(first.config().isAutoRead());
            assertTrue(budget.overloaded());
            assertFalse(budget.discoveryOverloaded());
            assertThrows(TooLongFrameException.class, () -> second.writeInbound(Unpooled.buffer().writeZero(1)));
            assertFalse(second.isActive());
            assertFalse(discovery.writeInbound(Unpooled.buffer().writeZero(16)));
            assertEquals(64, budget.usedBytes());
            assertTrue(budget.discoveryOverloaded());
            assertTrue(discovery.writeInbound(Unpooled.copiedBuffer(Message.TCP_MESSAGE_INDICATOR, StandardCharsets.US_ASCII)));
            ByteBuf received = discovery.readInbound();
            try { assertEquals(16, received.readableBytes()); }
            finally { received.release(); }
            assertEquals(48, budget.usedBytes());
            first.close();
            assertEquals(0, budget.usedBytes());
            assertFalse(budget.overloaded());
        } finally {
            first.finishAndReleaseAll();
            second.finishAndReleaseAll();
            discovery.finishAndReleaseAll();
        }
    }

    @Test void advancedPausesTheLargestConnectionThenResumesWithoutWaitingForItsNextRead() {
        var budget = new TcpMemoryBudget(settings(Mode.ADVANCED));
        var large = new EmbeddedChannel(new TCPFrameDecoder(64, budget, false));
        var small = new EmbeddedChannel(new TCPFrameDecoder(64, budget, false));
        try {
            large.freezeTime();
            large.writeInbound(Unpooled.buffer().writeZero(32));
            small.writeInbound(Unpooled.buffer().writeZero(5));
            large.runPendingTasks();
            small.runPendingTasks();
            assertFalse(large.config().isAutoRead());
            assertTrue(small.config().isAutoRead());
            large.advanceTimeBy(20, MILLISECONDS);
            large.runScheduledPendingTasks();
            assertTrue(large.config().isAutoRead());
            large.pipeline().remove(TCPFrameDecoder.class);
            assertEquals(5, budget.usedBytes());
        } finally {
            large.finishAndReleaseAll();
            small.finishAndReleaseAll();
        }
        assertEquals(0, budget.usedBytes());
    }

    @Test void adaptiveOverloadTracksLivePressureAndDoesNotChangeManualReadMode() {
        var usage = new AtomicInteger(89);
        var budget = new TcpMemoryBudget(settings(Mode.ADAPTIVE), usage::get);
        var data = new EmbeddedChannel(new TCPFrameDecoder(64, budget, false));
        try {
            data.config().setAutoRead(false);
            data.writeInbound(Unpooled.buffer().writeZero(2));
            assertFalse(budget.overloaded());
            usage.set(91);
            assertTrue(budget.overloaded());
            data.runPendingTasks();
            data.advanceTimeBy(20, MILLISECONDS);
            data.runScheduledPendingTasks();
            assertFalse(data.config().isAutoRead());
            usage.set(45);
            assertFalse(budget.overloaded());
            assertEquals(2, budget.usedBytes());
        } finally { data.finishAndReleaseAll(); }
        assertEquals(0, budget.usedBytes());
    }

    @Test void growthDoesNotRejectAnExactFitForSpeculativeSpareCapacity() {
        var budget = new TcpMemoryBudget(settings(Mode.SIMPLE));
        var channel = new EmbeddedChannel(new TCPFrameDecoder(128, budget, false));
        try {
            channel.writeInbound(Unpooled.buffer().writeZero(32));
            channel.writeInbound(Unpooled.buffer().writeZero(16));
            assertTrue(channel.isActive());
            assertEquals(48, budget.usedBytes());
        } finally { channel.finishAndReleaseAll(); }
        assertEquals(0, budget.usedBytes());
    }

    @Test void overBudgetFragmentReleasesTheEarlierFragmentWithoutWaitingForDelimiter() {
        var budget = new TcpMemoryBudget(settings(Mode.SIMPLE));
        var channel = new EmbeddedChannel(new TCPFrameDecoder(128, budget, false));
        try {
            channel.writeInbound(Unpooled.buffer().writeZero(32));
            var extra = Unpooled.buffer().writeZero(17);
            assertThrows(TooLongFrameException.class, () -> channel.writeInbound(extra));
            assertEquals(0, extra.refCnt());
            assertEquals(0, budget.usedBytes());
            assertFalse(channel.isActive());
        } finally { channel.finishAndReleaseAll(); }
    }
}
