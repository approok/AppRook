package com.approok.web.http.discoveryV2;

import com.approok.core.socket.tcp.TcpMemoryBudget;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMessage;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.util.ReferenceCountUtil;

/** Discovery-only guard, ahead of body collectors and join-status handling. */
final class DiscoveryBodyLimit extends ChannelInboundHandlerAdapter {
    private final int limit;
    private final TcpMemoryBudget budget;
    private TcpMemoryBudget.Reservation reservation;
    private int received;
    private boolean reading;
    private boolean stopped;

    DiscoveryBodyLimit(int limit, TcpMemoryBudget budget) {
        if (limit < 1) throw new IllegalArgumentException("A positive discovery body limit is required");
        this.limit = limit;
        this.budget = budget;
    }

    static int effective(int discovery, long endpoint) {
        int limit = discovery > 0 ? discovery : 1024 * 1024;
        return endpoint > 0 ? (int) Math.min(limit, endpoint) : limit;
    }

    @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (stopped) {
            ReferenceCountUtil.release(msg);
            return;
        }
        try {
            if (msg instanceof HttpMessage head) {
                if (reading || !head.decoderResult().isSuccess()) throw new IllegalArgumentException();
                if (head.headers().contains(HttpHeaderNames.CONTENT_LENGTH)) {
                    long declared = HttpUtil.getContentLength(head);
                    if (declared < 0 || declared > limit) throw new TooLongFrameException();
                }
                reading = true;
                if (budget != null) reservation = budget.begin(ctx.channel(), true);
            }
            if (msg instanceof HttpContent part) {
                int bytes = part.content().readableBytes();
                if (!reading || !part.decoderResult().isSuccess() || bytes > limit - received)
                    throw new TooLongFrameException();
                received += bytes;
                if (reservation != null) reservation.growTo(received);
            }
        } catch (IllegalArgumentException | TooLongFrameException rejected) {
            stopped = true;
            ReferenceCountUtil.release(msg);
            release();
            ctx.close();
            return;
        }
        try { ctx.fireChannelRead(msg); }
        finally { if (msg instanceof LastHttpContent) release(); }
    }

    private void release() {
        if (reservation != null) reservation.close();
        reservation = null;
        received = 0;
        reading = false;
    }

    @Override public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        release();
        super.channelInactive(ctx);
    }

    @Override public void handlerRemoved(ChannelHandlerContext ctx) {
        release();
    }
}
