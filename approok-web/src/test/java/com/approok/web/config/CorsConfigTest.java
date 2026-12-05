package com.approok.web.config;

import com.approok.core.json.Json;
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
    @Test void oldSettingsRetainThePublishedBehavior() {
        assertFalse(new CorsConfig().isAllowCrossOrigin());
        CorsConfig legacy = Json.decodeValue("""
                {"allow": true, "origins": "*", "allowedMethods": ["GET"]}
                """, CorsConfig.class);
        assertTrue(legacy.isAllowCrossOrigin());
        assertTrue(legacy.toNettyCorsConfig().isNullOriginAllowed());
        assertTrue(legacy.toNettyCorsConfig().isCredentialsAllowed());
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

    @Test void credentialSettingCanBeDisabledWithoutChangingWildcardOrigin() {
        CorsConfig policy = new CorsConfig().allow(true).allowCredentials(false);
        var response = preflight(policy, "https://client.example");
        assertEquals("*", response.origin);
        assertNull(response.credentials);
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
