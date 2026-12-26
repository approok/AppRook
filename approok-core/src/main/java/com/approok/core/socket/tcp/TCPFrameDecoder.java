package com.approok.core.socket.tcp;

import java.nio.charset.StandardCharsets;

import com.approok.core.message.Message;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.util.ByteProcessor;
import io.netty.util.ReferenceCountUtil;

/** Receives one bounded legacy TCP frame at a time, before message decoding. */
final class TCPFrameDecoder extends SimpleChannelInboundHandler<ByteBuf> {
    private static final byte[] DELIMITER = Message.TCP_MESSAGE_INDICATOR.getBytes(StandardCharsets.US_ASCII);
    private static final ByteProcessor FIND_MARKER = value -> value != DELIMITER[0];

    private final int limit;
    private final TcpMemoryBudget budget;
    private final boolean discovery;
    private TcpMemoryBudget.Reservation reservation;
    private ByteBuf body;
    private int matched;
    private boolean stopped;

    TCPFrameDecoder(int limit) {
        this(limit, new TcpMemoryBudget(TcpMemoryBudget.Settings.defaults()), false);
    }

    TCPFrameDecoder(int limit, TcpMemoryBudget budget, boolean discovery) {
        if (limit <= 0) throw new IllegalArgumentException("TCP frame limit must be positive");
        this.limit = limit;
        this.budget = budget;
        this.discovery = discovery;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, ByteBuf input) {
        try {
            while (!stopped && ctx.channel().isActive() && input.isReadable()) {
                if (matched == 0) readBody(ctx, input);
                else readDelimiter(ctx, input);
            }
        } catch (TooLongFrameException oversized) {
            stop();
            try {
                ctx.fireExceptionCaught(oversized);
            } finally {
                ctx.close();
            }
        }
    }

    private void readBody(ChannelHandlerContext ctx, ByteBuf input) {
        int start = input.readerIndex();
        int remaining = limit - (body == null ? 0 : body.readableBytes());
        int length = input.readableBytes();
        if (length > remaining) length = remaining + 1;
        int marker = input.forEachByte(start, length, FIND_MARKER);
        int data = marker < 0 ? length : marker - start;
        if (data != 0) bodyBuffer(ctx, data).writeBytes(input, data);
        if (marker >= 0) {
            input.skipBytes(1);
            matched = 1;
        }
    }

    private void readDelimiter(ChannelHandlerContext ctx, ByteBuf input) {
        if (input.getByte(input.readerIndex()) != DELIMITER[matched]) {
            // The marker's first byte occurs only once. A false prefix belongs to the body.
            int prefix = matched;
            matched = 0;
            bodyBuffer(ctx, prefix).writeBytes(DELIMITER, 0, prefix);
            return;
        }
        input.skipBytes(1);
        if (++matched != DELIMITER.length) return;

        matched = 0;
        ByteBuf frame = body;
        body = null;
        try (var completed = reservation) {
            reservation = null;
            if (frame != null) ctx.fireChannelRead(frame);
        }
    }

    private ByteBuf bodyBuffer(ChannelHandlerContext ctx, int additional) {
        int size = body == null ? 0 : body.readableBytes();
        if (additional > limit - size) {
            throw new TooLongFrameException("Inbound TCP frame exceeds " + limit + " bytes");
        }
        if (reservation == null) reservation = budget.begin(ctx.channel(), discovery);
        body = reservation.ensureCapacity(body, size + additional, limit);
        return body;
    }

    private void stop() {
        stopped = true;
        if (reservation != null) reservation.close();
        reservation = null;
        ReferenceCountUtil.release(body);
        body = null;
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        stop();
        super.channelInactive(ctx);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        stop();
        super.handlerRemoved(ctx);
    }
}
