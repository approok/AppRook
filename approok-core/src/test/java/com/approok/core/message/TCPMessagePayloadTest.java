package com.approok.core.message;

import com.approok.core.buffer.Buffer;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class TCPMessagePayloadTest {
    @Test void payloadRemainsReadableAfterTheSourceBufferIsReleased() {
        TCPMessage message = new TCPMessage();
        byte[] bytes = "{\"id\":7}".getBytes(UTF_8);
        Buffer source = Buffer.buffer(Unpooled.wrappedBuffer(bytes));
        try {
            message.setPayload(source);
        } finally {
            assertTrue(source.release());
        }

        assertArrayEquals(bytes, (byte[]) message.toJsonObject().getValue("payload"));
        Buffer payload = message.getPayload();
        try {
            assertEquals(7, payload.toJsonObject().getInteger("id"));
        } finally {
            payload.release();
        }
    }
}
