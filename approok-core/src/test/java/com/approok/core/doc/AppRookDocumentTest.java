package com.approok.core.doc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.approok.core.json.JsonObject;

class AppRookDocumentTest {
    @Test
    void passesANewDocumentDirectlyToALegacyConsumer() {
        AppRookDocument document = new Customer(42);
        assertCustomerFields(document);
    }

    @Test
    void preservesTheNewImplementationThroughJavaSerialization() throws Exception {
        AppRookDocument document = new Customer(42);
        assertEquals(document, roundTrip(document));
    }

    @Test
    void keepsCompactDocumentsUsableWithoutADowncast() throws Exception {
        WiDocument document = new CompactDocument(new String[]{"id"}, new Object[]{42}, 1);
        assertFalse(document instanceof AppRookDocument);
        assertEquals(1L, ObjectStreamClass.lookup(CompactDocument.class).getSerialVersionUID());
        CompactDocument restored = assertInstanceOf(CompactDocument.class, roundTrip(document));
        assertCustomerFields(restored);
    }

    private static void assertCustomerFields(WiDocument document) {
        assertEquals(42, document.get("id"));
        assertNull(document.get("missing"));
        assertEquals(Set.of("id"), document.fieldNames());
        assertEquals(42, document.toJsonObject().getInteger("id"));
    }

    private static Object roundTrip(WiDocument document) throws IOException, ClassNotFoundException {
        var bytes = new ByteArrayOutputStream();
        try (var output = new ObjectOutputStream(bytes)) {
            output.writeObject(document);
        }
        try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
            return input.readObject();
        }
    }

    private record Customer(int id) implements AppRookDocument {
        @Override
        public Object get(String name) {
            return "id".equals(name) ? id : null;
        }

        @Override
        public Set<String> fieldNames() {
            return Set.of("id");
        }

        @Override
        public JsonObject toJsonObject() {
            return new JsonObject().put("id", id);
        }
    }
}
