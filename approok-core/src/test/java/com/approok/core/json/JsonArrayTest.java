package com.approok.core.json;

import java.util.List;

import com.approok.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class JsonArrayTest {
    @Test void nestedObjectsRetainTheirOrderThroughBufferAndStream() {
        JsonArray rows = new JsonArray(List.of(new JsonObject().put("id", 7), new JsonObject().put("id", 3)));
        Buffer encoded = rows.toBuffer();
        try {
            JsonArray decoded = encoded.toJsonArray();
            assertEquals(7, decoded.getJsonObject(0).getInteger("id"));
            assertEquals(List.of(7, 3),
                    decoded.streamAsJsonObject().map(row -> row.getInteger("id")).toList());
        } finally {
            encoded.release();
        }
    }

    @Test void prettyPrintedPojoArrayCanBeReadAsObjects() {
        record Item(String name) {}
        JsonArray rows = new JsonArray(List.of(new Item("first"), new Item("last")));
        JsonArray decoded = new JsonArray(rows.toPrettyString());
        assertEquals(List.of("first", "last"),
                decoded.streamAsJsonObject().map(row -> row.getString("name")).toList());
    }
}
