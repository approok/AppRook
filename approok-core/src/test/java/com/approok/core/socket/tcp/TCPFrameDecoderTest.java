package com.approok.core.socket.tcp;

import java.nio.charset.StandardCharsets;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.TooLongFrameException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TCPFrameDecoderTest {
    @Test
    void acceptsExactLimitAcrossEveryDelimiterSplit() {
        String first = "abcd";
        String wire = first + "<EOM>";
        for (int split = first.length(); split < wire.length(); split++) {
            var channel = new EmbeddedChannel(new TCPFrameDecoder(first.length()));
            try {
                assertFalse(channel.writeInbound(bytes(wire.substring(0, split))));
                assertTrue(channel.writeInbound(bytes(wire.substring(split) + "<EOM>xy<EOM>")));
                assertEquals(first, frame(channel));
                assertEquals("xy", frame(channel));
                assertNull(channel.readInbound());
                assertTrue(channel.isActive());
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test
    void keepsAnOrdinaryPartialDelimiterInTheBody() {
        var channel = new EmbeddedChannel(new TCPFrameDecoder(8));
        try {
            assertFalse(channel.writeInbound(bytes("xy<EO")));
            assertTrue(channel.writeInbound(bytes("NE<EOM>")));
            assertEquals("xy<EONE", frame(channel));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void closesBeforeForwardingAnOverLimitFrame() {
        var channel = new EmbeddedChannel(new TCPFrameDecoder(4));
        try {
            var input = bytes("ok<EOM>abcde<EOM>no<EOM>");
            assertThrows(TooLongFrameException.class, () -> channel.writeInbound(input));
            assertEquals("ok", frame(channel));
            assertNull(channel.readInbound());
            assertFalse(channel.isActive());
            assertEquals(0, input.refCnt());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void closesWhenAnIncompleteFrameCrossesTheBudget() {
        var channel = new EmbeddedChannel(new TCPFrameDecoder(4));
        try {
            assertFalse(channel.writeInbound(bytes("ab")));
            assertFalse(channel.writeInbound(bytes("cd")));
            assertThrows(TooLongFrameException.class, () -> channel.writeInbound(bytes("e")));
            assertFalse(channel.isActive());
            assertNull(channel.readInbound());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static ByteBuf bytes(String value) {
        return Unpooled.copiedBuffer(value, StandardCharsets.US_ASCII);
    }

    private static String frame(EmbeddedChannel channel) {
        ByteBuf body = channel.readInbound();
        assertNotNull(body);
        try {
            return body.toString(StandardCharsets.US_ASCII);
        } finally {
            body.release();
        }
    }
}
