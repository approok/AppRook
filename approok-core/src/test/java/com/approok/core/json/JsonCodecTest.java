package com.approok.core.json;

import com.approok.core.buffer.Buffer;
import com.fasterxml.jackson.core.JsonProcessingException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

class JsonCodecTest {
    record Item(String name, int count) {}

    @Test void malformedJsonReportsADecodeErrorForTextAndBuffer() {
        String malformed = "{";
        var textError = assertThrows(JsonDecodeException.class, () -> Json.decodeValue(malformed, Item.class));
        assertInstanceOf(JsonProcessingException.class, textError.getCause());

        Buffer buffer = Buffer.buffer(malformed);
        try {
            var bufferError = assertThrows(JsonDecodeException.class, () -> Json.decodeValue(buffer, Item.class));
            assertInstanceOf(JsonProcessingException.class, bufferError.getCause());
        } finally {
            buffer.release();
        }
    }

    @Test void textAndBufferCodecsPreserveRecordFields() {
        Item item = new Item("café", 17);
        assertEquals(item, Json.decodeValue(Json.encode(item), Item.class));
        assertEquals(item, Json.decodeValue(Json.encodePrettily(item), Item.class));
        Buffer encoded = Json.encodeToBuffer(item);
        try {
            assertEquals(17, encoded.toJsonObject().getInteger("count"));
            assertEquals(item, Json.decodeValue(encoded, Item.class));
        } finally {
            encoded.release();
        }
    }
}
