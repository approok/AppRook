package com.approok.core.buffer;

import io.netty.buffer.ByteBuf;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class BufferTest {
    @Test void stringFactoriesUseUtf8ByDefaultAndHonorAnExplicitCharset() {
        String text = "café";
        Buffer utf8 = Buffer.buffer(text);
        Buffer latin1 = Buffer.buffer(text, ISO_8859_1);
        try {
            assertArrayEquals(text.getBytes(UTF_8), utf8.getBytes());
            assertArrayEquals(text.getBytes(ISO_8859_1), latin1.getBytes());
        } finally {
            utf8.release();
            latin1.release();
        }
    }

    @Test void wrappingANettyBufferSharesItsContentsAndReferenceCount() {
        ByteBuf source = AppRookByteBufAllocator.DEFAULT.directBuffer(4).writeInt(42);
        try {
            Buffer wrapped = Buffer.buffer(source);
            assertEquals(42, wrapped.getInt(0));
            wrapped.setInt(0, 73);
            assertEquals(73, source.getInt(0));
            assertTrue(wrapped.release());
            assertEquals(0, source.refCnt());
        } finally {
            if (source.refCnt() > 0) source.release();
        }
    }
}
