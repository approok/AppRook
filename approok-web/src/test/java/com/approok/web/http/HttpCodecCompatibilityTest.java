package com.approok.web.http;

import com.approok.web.config.HttpServerConfig;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import org.junit.jupiter.api.Test;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.junit.jupiter.api.Assertions.*;

class HttpCodecCompatibilityTest {
    @Test
    void appRookCodecsPairEachFinalResponseWithItsRequest() {
        var decoder = new AppRookHttpRequestDecoder(new HttpServerConfig());
        checkResponses(decoder, new AppRookHttpResponseEncoder(decoder));
    }

    @Test
    void legacyCodecsKeepTheirConstructorDescriptorsAndAllowLookupByEitherName() throws Exception {
        WiLabsHttpRequestDecoder.class.getConstructor(HttpServerConfig.class);
        WiLabsHttpResponseEncoder.class.getConstructor(WiLabsHttpRequestDecoder.class);
        var decoder = new WiLabsHttpRequestDecoder(new HttpServerConfig());
        var encoder = new WiLabsHttpResponseEncoder(decoder);
        checkResponses(decoder, encoder);
    }

    @Test
    void listenerPipelineKeepsOneCodecPairForBothApiNames() {
        var channel = new EmbeddedChannel();
        try {
            AppRookHttpRequestDecoder.installCodecs(channel.pipeline(), new HttpServerConfig());
            var decoder = assertInstanceOf(WiLabsHttpRequestDecoder.class, channel.pipeline().get("requestDecoder"));
            var encoder = assertInstanceOf(WiLabsHttpResponseEncoder.class, channel.pipeline().get("responseEncoder"));
            assertSame(decoder, channel.pipeline().get(WiLabsHttpRequestDecoder.class));
            assertSame(encoder, channel.pipeline().get(WiLabsHttpResponseEncoder.class));
            checkResponses(channel, decoder, encoder);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static void checkResponses(AppRookHttpRequestDecoder decoder, AppRookHttpResponseEncoder encoder) {
        var channel = new EmbeddedChannel(decoder, encoder);
        try {
            checkResponses(channel, decoder, encoder);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static void checkResponses(EmbeddedChannel channel, AppRookHttpRequestDecoder decoder,
                                       AppRookHttpResponseEncoder encoder) {
        assertSame(decoder, channel.pipeline().get(decoder.getClass()));
        assertSame(encoder, channel.pipeline().get(encoder.getClass()));
        assertSame(decoder, channel.pipeline().get(AppRookHttpRequestDecoder.class));
        assertSame(encoder, channel.pipeline().get(AppRookHttpResponseEncoder.class));
        channel.writeInbound(Unpooled.copiedBuffer(
                "HEAD /first HTTP/1.1\r\nHost: localhost\r\n\r\nGET /second HTTP/1.1\r\nHost: localhost\r\n\r\n",
                US_ASCII));
        for (var method : new HttpMethod[]{HttpMethod.HEAD, HttpMethod.GET}) {
            var request = assertInstanceOf(HttpRequest.class, channel.readInbound());
            assertEquals(method, request.method());
            assertInstanceOf(LastHttpContent.class, channel.readInbound()).release();
        }

        channel.writeOutbound(new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE));
        assertTrue(readWire(channel).startsWith("HTTP/1.1 100 "));
        assertEquals("", responseBody(channel, "head-body"));
        assertEquals("get-body", responseBody(channel, "get-body"));
    }

    private static String responseBody(EmbeddedChannel channel, String body) {
        var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK,
                Unpooled.copiedBuffer(body, US_ASCII));
        response.headers().setInt("Content-Length", response.content().readableBytes());
        channel.writeOutbound(response);
        String wire = readWire(channel);
        assertTrue(wire.startsWith("HTTP/1.1 200 "), wire);
        int end = wire.indexOf("\r\n\r\n");
        assertTrue(end >= 0, wire);
        return wire.substring(end + 4);
    }

    private static String readWire(EmbeddedChannel channel) {
        var result = new StringBuilder();
        ByteBuf part;
        while ((part = channel.readOutbound()) != null) {
            try {
                result.append(part.toString(US_ASCII));
            } finally {
                part.release();
            }
        }
        return result.toString();
    }
}
