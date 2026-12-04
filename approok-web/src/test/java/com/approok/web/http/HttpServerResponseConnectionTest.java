package com.approok.web.http;

import static org.junit.jupiter.api.Assertions.*;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.*;
import org.junit.jupiter.api.Test;

class HttpServerResponseConnectionTest {
    @Test void non200ResponsesAdvertiseClosureBeforeClosingTheSocket() {
        for (HttpResponseStatus status : new HttpResponseStatus[] {
                HttpResponseStatus.BAD_REQUEST, HttpResponseStatus.UNAUTHORIZED,
                HttpResponseStatus.CREATED, HttpResponseStatus.INTERNAL_SERVER_ERROR }) {
            verify(HttpVersion.HTTP_1_1, status, true, false, false, false);
        }
    }

    @Test void successfulPersistentResponseRemainsReusable() {
        verify(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, true, false, false, true);
    }

    @Test void forcedCloseIsAdvertisedForSuccessfulResponses() {
        verify(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, true, true, false, false);
    }

    @Test void nonPersistentRequestClosesSuccessfulResponse() {
        verify(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, false, false, false, false);
    }

    @Test void explicitConnectionCloseIsHonored() {
        verify(HttpVersion.HTTP_1_1, HttpResponseStatus.OK, true, false, true, false);
    }

    @Test void http10PersistenceIsExplicitlyAdvertised() {
        verify(HttpVersion.HTTP_1_0, HttpResponseStatus.OK, true, false, false, true);
    }

    @Test void statusCodeControlsPersistenceRatherThanStatusObjectIdentity() {
        verify(HttpVersion.HTTP_1_1, new HttpResponseStatus(200, "OK"), true, false, false, true);
    }

    private static void verify(HttpVersion version, HttpResponseStatus status, boolean keepAlive,
            boolean forceClose, boolean closeHeader, boolean expectedPersistent) {
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        try {
            HttpServerResponse response = new HttpServerResponse(channel.pipeline().firstContext(), version, status, keepAlive);
            if (closeHeader) response.headers().set(HttpHeaderNames.CONNECTION, HttpHeaderValues.CLOSE);
            if (forceClose) response.endAndClose(); else response.end();
            channel.runPendingTasks();
            FullHttpResponse written = channel.readOutbound();
            try {
                assertEquals(expectedPersistent, HttpUtil.isKeepAlive(written), status.toString());
                assertEquals(expectedPersistent, channel.isActive(), status.toString());
                assertEquals(0, HttpUtil.getContentLength(written));
            } finally { written.release(); }
        } finally { channel.finishAndReleaseAll(); }
    }
}
