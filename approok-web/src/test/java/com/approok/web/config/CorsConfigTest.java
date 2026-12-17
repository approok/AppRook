package com.approok.web.config;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.cors.CorsHandler;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CorsConfigTest {
    @Test void disabledLegacyWildcardRemainsReadable() {
        assertFalse(new CorsConfig().isAllowCrossOrigin());
        CorsConfig legacy = Json.decodeValue("""
                {"allow": false, "origins": "*", "allowedMethods": ["GET"]}
                """, CorsConfig.class);
        assertFalse(legacy.isAllowCrossOrigin());
        assertEquals("*", legacy.allowOrigins());
    }

    @Test void jsonSingleAndArrayKeepTheirOriginalShape() {
        HttpServerConfig single = Json.decodeValue("""
                {"corsConfig":{"allow":true,"origins":"https://ui.example.test"}}
                """, HttpServerConfig.class);
        var singleJson = new JsonObject(Json.encode(single.getCorsConfig()));
        assertEquals("https://ui.example.test", single.getCorsConfig().allowOrigins());
        assertEquals("https://ui.example.test", singleJson.getValue("origins"));

        HttpServerConfig multiple = assertDoesNotThrow(() -> Json.decodeValue("""
                {"corsConfig":{"allow":true,"origins":["https://ui.example.test","https://admin.example.test:8443"]}}
                """, HttpServerConfig.class), "the existing JSON origins field must also accept an array");
        var arrayJson = new JsonObject(Json.encode(multiple.getCorsConfig()));
        assertNotNull(arrayJson.getJsonArray("origins"));
        assertEquals("[\"https://ui.example.test\",\"https://admin.example.test:8443\"]",
                arrayJson.getJsonArray("origins").encode());
        assertFalse(arrayJson.containsKey("originList"));
    }

    @Test void explicitJsonOptionsKeepNamedOriginWithoutAddingCredentialsOrNull() {
        HttpServerConfig listener = Json.decodeValue("""
                {"corsConfig": {"allow": true, "origins": "https://client.example",
                  "allowedMethods": ["GET"], "allowCredentials": false, "allowAdditionalNullOrigin": false}}
                """, HttpServerConfig.class);
        CorsConfig policy = listener.getCorsConfig();

        var ordinary = preflight(policy, "https://client.example");
        var opaque = preflight(policy, "null");
        assertEquals("https://client.example", ordinary.origin);
        assertNull(ordinary.credentials);
        assertNull(opaque.origin);
        assertNull(opaque.credentials);
    }

    private static Headers preflight(CorsConfig policy, String origin) {
        EmbeddedChannel channel = new EmbeddedChannel(new CorsHandler(policy.toNettyCorsConfig()));
        try {
            var request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.OPTIONS, "/profile");
            request.headers().set(HttpHeaderNames.ORIGIN, origin);
            request.headers().set(HttpHeaderNames.ACCESS_CONTROL_REQUEST_METHOD, "GET");
            channel.writeInbound(request);
            FullHttpResponse response = channel.readOutbound();
            assertNotNull(response);
            try {
                return new Headers(response.headers().get(HttpHeaderNames.ACCESS_CONTROL_ALLOW_ORIGIN),
                        response.headers().get(HttpHeaderNames.ACCESS_CONTROL_ALLOW_CREDENTIALS));
            } finally {
                response.release();
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private record Headers(String origin, String credentials) {}
}
