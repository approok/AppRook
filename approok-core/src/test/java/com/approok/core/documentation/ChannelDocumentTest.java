package com.approok.core.documentation;

import org.junit.jupiter.api.Test;

import static com.approok.core.documentation.ChannelDocument.FieldLocation.QUERY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ChannelDocumentTest {
    @Test void buildsAStableDocumentWithSharedResponseDefinitions() {
        var builder = ChannelDocument.builder("Read order")
                .input(input -> input.parameter(QUERY, "id", String.class, true, "Order ID"))
                .response("200", "Found", output -> output.payload(String.class, true))
                .response("404", "Missing")
                .exception(IllegalArgumentException.class, "404", "Unknown ID")
                .exception(IllegalStateException.class, "404", "Order was removed");

        ChannelDocument document = builder.build();
        builder.response("500", "Internal failure");

        assertEquals(2, document.responses().size());
        assertEquals(2, document.exceptions().size());
        assertEquals("id", document.input().fields().getFirst().name());
        assertEquals(String.class, document.responses().getFirst().message().payload().orElseThrow().schema());
        assertTrue(document.responses().getLast().message().payload().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> document.input().fields().clear());
    }

    @Test void rejectsUndefinedExceptionResponsesAndDuplicateCodes() {
        var builder = ChannelDocument.builder("Add order")
                .exception(IllegalArgumentException.class, "bad-input", "Invalid order");
        assertThrows(IllegalArgumentException.class, builder::build);
        builder.response("bad-input", "Invalid order");
        assertThrows(IllegalArgumentException.class, () -> builder.response("bad-input", "Another response"));
        assertEquals("bad-input", builder.build().responses().getFirst().code());
    }
}
