package com.approok.web.http.route;

import org.junit.jupiter.api.Test;

import static com.approok.core.documentation.ChannelDocument.FieldLocation.QUERY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.approok.core.documentation.ChannelDocument;

class HttpOpenApiTest {
    @Test void mapsParametersPayloadsHeadersAndExceptionDescriptions() {
        var document = ChannelDocument.builder("Create an order")
                .input(input -> input.parameter(QUERY, "notify", boolean.class, false, "Send notification")
                        .header("Authorization", String.class, true, "Access token")
                        .payload("application/json", Order.class, true, "{\"quantity\":2}"))
                .response("201", "Created", output -> output.header("Location", String.class, true, "Order URL"))
                .response("409", "Conflict", output -> output.payload(
                        "application/problem+json", ErrorBody.class, true, "{\"message\":\"Out of stock\"}"))
                .exception(IllegalStateException.class, "409", "Insufficient stock")
                .build();

        var operation = HttpOpenApi.operation(document);
        assertEquals(1, operation.getJsonArray("parameters").size());
        var parameter = operation.getJsonArray("parameters").getJsonObject(0);
        assertEquals("query", parameter.getString("in"));
        assertEquals("boolean", parameter.getJsonObject("schema").getString("type"));

        var request = operation.getJsonObject("requestBody");
        assertTrue(request.getBoolean("required"));
        var body = request.getJsonObject("content").getJsonObject("application/json");
        assertEquals(2, body.getJsonObject("example").getInteger("quantity"));
        assertEquals("integer", body.getJsonObject("schema").getJsonObject("properties")
                .getJsonObject("quantity").getString("type"));

        var created = operation.getJsonObject("responses").getJsonObject("201");
        assertTrue(created.getJsonObject("headers").getJsonObject("Location").getBoolean("required"));
        assertFalse(created.containsKey("content"));
        var conflict = operation.getJsonObject("responses").getJsonObject("409");
        assertTrue(conflict.getString("description").contains("Insufficient stock"));
        assertFalse(operation.encode().contains("IllegalStateException"));
        assertEquals("Out of stock", conflict.getJsonObject("content").getJsonObject("application/problem+json")
                .getJsonObject("example").getString("message"));
    }

    @Test void rejectsMessageCodesAndMalformedHttpExamples() {
        var message = ChannelDocument.builder("Read order").response("ORDER_MISSING", "Missing").build();
        assertThrows(IllegalArgumentException.class, () -> HttpOpenApi.operation(message));

        var invalidExample = ChannelDocument.builder("Read order")
                .response("200", "Found", output -> output.payload("application/json", Order.class, true, "{} {}"))
                .build();
        assertThrows(IllegalArgumentException.class, () -> HttpOpenApi.operation(invalidExample));
    }

    private record Order(int quantity) {}
    private record ErrorBody(String message) {}
}
