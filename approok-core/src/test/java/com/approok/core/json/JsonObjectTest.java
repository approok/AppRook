package com.approok.core.json;

import java.util.List;
import java.util.Map;
import java.util.Set;

import com.approok.core.buffer.Buffer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JsonObjectTest {
    @Test void typedGettersConvertNumericStringsAndNumbers() {
        JsonObject values = new JsonObject().put("quantity", "23").put("price", "7.25")
                .put("total", "4000000000").put("numeric", 4.5);
        assertEquals(23, values.getInteger("quantity"));
        assertEquals(7.25d, values.getDouble("price"));
        assertEquals(7.25f, values.getFloat("price"));
        assertEquals(4_000_000_000L, values.getLong("total"));
        assertEquals(4, values.getInteger("numeric"));
        assertNull(values.getDouble("missing"));
        assertNull(values.getFloat("missing"));
    }

    @Test void booleanGetterAcceptsTheSupportedFormsAndRejectsOtherValues() {
        JsonObject values = new JsonObject();
        for (Object value : List.of("true", true, 1, "1")) {
            assertTrue(values.put("flag", value).getBoolean("flag"));
        }
        for (Object value : List.of("False", false, 0, "0")) {
            assertFalse(values.put("flag", value).getBoolean("flag"));
        }
        for (Object value : List.of("invalid", 37.8, Map.of("id", 1))) {
            values.put("flag", value);
            assertThrows(ClassCastException.class, () -> values.getBoolean("flag"));
        }
    }

    @Test void nestedMapAndArrayFieldsSurviveEncoding() {
        JsonObject source = new JsonObject().put("attr", Map.of("city", "İzmir"))
                .put("rows", new JsonArray().add(new JsonObject().put("id", 7)));
        Buffer encoded = new JsonObject(source.toMap()).toBuffer();
        try {
            JsonObject decoded = encoded.toJsonObject();
            assertEquals(Set.of("attr", "rows"), Set.copyOf(decoded.fieldNames()));
            assertEquals("İzmir", decoded.getJsonObject("attr").getString("city"));
            assertEquals(7, decoded.getJsonArray("rows").getJsonObject(0).getInteger("id"));
        } finally {
            encoded.release();
        }
    }

    @Test void readsAnArrayStoredAsAJsonString() {
        JsonObject value = new JsonObject().put("actions", "[{\"name\":\"assign\"}]");
        assertEquals("assign", value.getJsonArray("actions").getJsonObject(0).getString("name"));
    }
}
