package com.approok.stream.socket;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;

class StreamFrameDecoderTest {

    private static final String DELIMITER = "<EOM>";
    private static final int LIMIT = 32;
    private static final String FULL = "body".repeat(LIMIT / 4);

    @Test
    void acceptsBelowAndAtLimitAndRejectsCompleteOversizedFrame() {
        try (var probe = new Probe()) {
            probe.receive(FULL.substring(1) + DELIMITER + FULL + DELIMITER);
            probe.assertFrame(FULL.substring(1));
            probe.assertFrame(FULL);
            probe.receive(FULL + "x" + DELIMITER);
            probe.assertRejected();
        }
    }

    @Test
    void acceptsAnAtLimitFrameAtEverySplitOfTheDelimiter() {
        for (int split = 1; split < DELIMITER.length(); split++) {
            try (var probe = new Probe()) {
                probe.receive(FULL + DELIMITER.substring(0, split));
                assertNull(probe.channel.readInbound());
                assertTrue(probe.channel.isActive(), "delimiter split " + split);
                probe.receive(DELIMITER.substring(split));
                probe.assertFrame(FULL);
                assertNull(probe.errors.cause);
            }
        }
    }

    @Test
    void retainsBodyBytesWhenPartialDelimiterDoesNotMatch() {
        String payload = "one<EX<EOX<<EOMX";
        try (var probe = new Probe()) {
            for (char part : (payload + DELIMITER).toCharArray()) {
                probe.receive(String.valueOf(part));
            }
            probe.assertFrame(payload);
            assertNull(probe.errors.cause);
        }
    }

    @Test
    void rejectsImmediatelyWhenAnUnterminatedFramePassesTheLimit() {
        try (var probe = new Probe()) {
            probe.receive(FULL);
            assertTrue(probe.channel.isActive());
            assertEquals(1, probe.allocator.buffer.refCnt());
            probe.receive("x");
            probe.assertRejected();
            assertEquals(0, probe.allocator.buffer.refCnt());
        }
    }

    @Test
    void partialDelimiterOnlyUsesTheBudgetIfItStopsMatching() {
        try (var probe = new Probe()) {
            probe.receive(FULL + "<EOM");
            assertTrue(probe.channel.isActive());
            probe.receive("x");
            probe.assertRejected();
        }
    }

    @Test
    void limitsEachFrameInACombinedReadAndStopsAtTheFirstViolation() {
        try (var probe = new Probe()) {
            probe.receive(FULL + DELIMITER + DELIMITER + FULL + DELIMITER + "end" + DELIMITER);
            probe.assertFrame(FULL);
            probe.assertFrame(FULL);
            probe.assertFrame("end");
            assertTrue(probe.channel.isActive());

            probe.receive("good" + DELIMITER + FULL + "x" + DELIMITER + "after" + DELIMITER);
            probe.assertFrame("good");
            probe.assertRejected();
        }
    }

    @Test
    void releasesTheIncompleteFrameOnDisconnect() {
        try (var probe = new Probe()) {
            probe.receive("incomplete<EO");
            assertEquals(1, probe.allocator.buffer.refCnt());
            probe.channel.close().syncUninterruptibly();

            assertEquals(0, probe.allocator.buffer.refCnt());
            assertNull(probe.channel.readInbound());
            assertNull(probe.errors.cause);
        }
    }

    @Test
    void rejectsNonpositiveLimits() {
        assertThrows(IllegalArgumentException.class, () -> new StreamFrameDecoder(0));
        assertThrows(IllegalArgumentException.class, () -> new StreamFrameDecoder(-1));
    }

    private static final class Probe implements AutoCloseable {
        final ErrorObserver errors = new ErrorObserver();
        final EmbeddedChannel channel = new EmbeddedChannel(new StreamFrameDecoder(LIMIT), errors);
        final RecordingAllocator allocator = new RecordingAllocator();

        Probe() {
            channel.config().setAllocator(allocator);
        }

        void receive(String input) {
            ByteBuf bytes = Unpooled.copiedBuffer(input, StandardCharsets.US_ASCII);
            channel.writeInbound(bytes);
            assertEquals(0, bytes.refCnt());
        }

        void assertFrame(String body) {
            ByteBuf actual = channel.readInbound();
            assertNotNull(actual, "missing frame");
            try {
                assertEquals(body, actual.toString(StandardCharsets.US_ASCII));
            } finally {
                actual.release();
            }
        }

        void assertRejected() {
            assertTrue(errors.cause instanceof TooLongFrameException);
            assertEquals(1, errors.count);
            assertFalse(channel.isActive());
            assertNull(channel.readInbound());
        }

        @Override
        public void close() {
            channel.finishAndReleaseAll();
        }
    }

    private static final class ErrorObserver extends ChannelInboundHandlerAdapter {
        Throwable cause;
        int count;

        @Override
        public void exceptionCaught(ChannelHandlerContext ctx, Throwable error) {
            cause = error;
            count++;
        }
    }

    private static final class RecordingAllocator extends AbstractByteBufAllocator {
        ByteBuf buffer;

        @Override
        protected ByteBuf newHeapBuffer(int initialCapacity, int maxCapacity) {
            buffer = Unpooled.buffer(initialCapacity, maxCapacity);
            return buffer;
        }

        @Override
        protected ByteBuf newDirectBuffer(int initialCapacity, int maxCapacity) {
            buffer = Unpooled.directBuffer(initialCapacity, maxCapacity);
            return buffer;
        }

        @Override
        public boolean isDirectBufferPooled() {
            return false;
        }
    }
}
