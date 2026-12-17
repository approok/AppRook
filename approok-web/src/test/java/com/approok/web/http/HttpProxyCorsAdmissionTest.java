package com.approok.web.http;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpRequest;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpResponse;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.cors.CorsConfigBuilder;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HttpProxyCorsAdmissionTest {
    private static final String FIRST_ORIGIN = "https://first.example.test";
    private static final String DEFERRED_ORIGIN = "https://deferred.example.test";
    private static final String SECOND_ORIGIN = "https://second.example.test";
    private static final String WORK_HEADER = "X-Test-Work";

    @Test
    void updatesCorsStateOnlyForAcceptedRequestHeadsBetweenTwoNormalResponses() {
        var policy = CorsConfigBuilder.forOrigins(FIRST_ORIGIN, DEFERRED_ORIGIN, SECOND_ORIGIN).build();
        var ready = new AtomicBoolean(true);
        var admissionChecks = new ArrayList<Boolean>();
        var channel = new EmbeddedChannel(HttpProxyServerChannelInitializer.corsHandler(policy, () -> {
            boolean accepts = ready.get();
            admissionChecks.add(accepts);
            return accepts;
        }));

        try {
            forwardRequest(channel, "/first", FIRST_ORIGIN);
            ready.set(false);
            forwardRequest(channel, "/deferred", DEFERRED_ORIGIN);
            assertTrue(channel.outboundMessages().isEmpty(), "the CORS handler must not answer the deferred work");
            assertEquals(List.of(true, false), admissionChecks);

            writeResponse(channel, "first");
            ready.set(true);
            forwardRequest(channel, "/second", SECOND_ORIGIN);
            writeResponse(channel, "second");

            assertResponse(channel, "first", FIRST_ORIGIN);
            assertResponse(channel, "second", SECOND_ORIGIN);
            assertEquals(List.of(true, false, true), admissionChecks);
            assertTrue(channel.outboundMessages().isEmpty(), "each accepted request has one response");
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static void forwardRequest(EmbeddedChannel channel, String path, String origin) {
        var request = new DefaultFullHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, path);
        request.headers().set(HttpHeaderNames.ORIGIN, origin);
        channel.writeInbound(request);
        Object forwarded = channel.readInbound();
        try {
            assertSame(request, forwarded, "the CORS handler must pass ordinary work downstream unchanged");
            assertEquals(origin, request.headers().get(HttpHeaderNames.ORIGIN));
        } finally {
            ReferenceCountUtil.release(forwarded);
        }
    }

    private static void writeResponse(EmbeddedChannel channel, String work) {
        var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        response.headers().set(WORK_HEADER, work);
        assertTrue(channel.writeOutbound(response));
    }

    private static void assertResponse(EmbeddedChannel channel, String work, String origin) {
        Object outbound = channel.readOutbound();
        try {
            var response = assertInstanceOf(FullHttpResponse.class, outbound);
            assertEquals(HttpResponseStatus.OK, response.status());
            assertEquals(work, response.headers().get(WORK_HEADER));
            assertEquals(List.of(origin), response.headers().getAll(HttpHeaderNames.ACCESS_CONTROL_ALLOW_ORIGIN));
        } finally {
            ReferenceCountUtil.release(outbound);
        }
    }
}
