package com.approok.core.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class CompactDocumentTest {
    @Test
    void usesOnlyTheDeclaredFieldsAndConvertsNestedDocumentsToJson() {
        var child = new CompactDocument(new String[]{"id"}, new Object[]{42}, 1);
        var parent = new CompactDocument(new String[]{"child", "unused"}, new Object[]{child, 99}, 1);

        assertEquals(1, parent.size());
        assertNull(parent.get("unused"));
        assertEquals(42, parent.toJsonObject().getJsonObject("child").getInteger("id"));
    }

    @Test
    void rejectsASizeLargerThanTheValueArray() {
        assertThrows(IllegalArgumentException.class,
                () -> new CompactDocument(new String[]{"id"}, new Object[0], 1));
    }
}
