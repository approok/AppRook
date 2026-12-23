package com.approok.web.http.discoveryV2;

import static org.junit.jupiter.api.Assertions.*;

import com.approok.core.socket.tcp.TcpMemoryBudget;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.*;
import org.junit.jupiter.api.Test;

class DiscoveryBodyLimitTest {
    private final TcpMemoryBudget budget = new TcpMemoryBudget(
            new TcpMemoryBudget.Settings(null, 16L, 4L, null, null, null));

    @Test void tighterEndpointLimitAlwaysWins() {
        assertEquals(1024 * 1024, DiscoveryBodyLimit.effective(0, 5 << 20));
        assertEquals(512, DiscoveryBodyLimit.effective(1024, 512));
        assertEquals(512, DiscoveryBodyLimit.effective(512, 1024));
    }

    @Test void oversizedRequestOrResponseIsRejectedAtTheHeader() {
        for (var head : new HttpMessage[] {request(), response()}) {
            var channel = channel();
            try {
                HttpUtil.setContentLength(head, Long.MAX_VALUE);
                assertFalse(channel.writeInbound(head));
                assertFalse(channel.isActive());
                assertNull(channel.readInbound());
            } finally { channel.finishAndReleaseAll(); }
        }
    }

    @Test void chunkedOverflowIsRejectedBeforeTheLastChunkAndTheConnectionIsClosed() {
        var channel = channel();
        try {
            var head = request();
            HttpUtil.setTransferEncodingChunked(head, true);
            channel.writeInbound(head);
            channel.writeInbound(new DefaultHttpContent(Unpooled.buffer().writeZero(8)));
            var excess = new DefaultHttpContent(Unpooled.buffer().writeZero(1));
            channel.writeInbound(excess);
            assertEquals(0, excess.refCnt());
            assertFalse(channel.isActive());
            assertEquals(2, channel.inboundMessages().size());
        } finally { channel.finishAndReleaseAll(); }
    }

    @Test void exactLimitAppliesPerMessageAndIncompleteBodiesReturnTheirBudget() {
        var channel = channel();
        var second = channel();
        try {
            for (int i = 0; i < 3; i++) {
                channel.writeInbound(response());
                channel.writeInbound(new DefaultLastHttpContent(Unpooled.buffer().writeZero(8)));
                assertTrue(channel.isActive());
            }
            channel.writeInbound(response());
            channel.writeInbound(new DefaultHttpContent(Unpooled.buffer().writeZero(8)));
            second.writeInbound(request());
            second.writeInbound(new DefaultHttpContent(Unpooled.buffer().writeZero(8)));
            assertTrue(budget.overloaded());
            channel.close();
            assertFalse(budget.overloaded());
        } finally {
            channel.finishAndReleaseAll();
            second.finishAndReleaseAll();
        }
    }

    private EmbeddedChannel channel() { return new EmbeddedChannel(new DiscoveryBodyLimit(8, budget)); }
    private static HttpRequest request() { return new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/"); }
    private static HttpResponse response() { return new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK); }
}
