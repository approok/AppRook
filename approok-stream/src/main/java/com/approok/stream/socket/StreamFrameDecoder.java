package com.approok.stream.socket;

import java.nio.charset.StandardCharsets;

import com.approok.core.message.Message;
import com.approok.core.socket.tcp.TcpMemoryBudget;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.util.ByteProcessor;
import io.netty.util.ReferenceCountUtil;

/** Splits the Stream wire format without cumulating an entire network read. */
final class StreamFrameDecoder extends SimpleChannelInboundHandler<ByteBuf> {

    static final int DEFAULT_MAX_FRAME_BYTES = 4 * 1024 * 1024;

    private static final byte[] DELIMITER = Message.TCP_MESSAGE_INDICATOR.getBytes(StandardCharsets.US_ASCII);
    private static final ByteProcessor FIND_DELIMITER_START = value -> value != DELIMITER[0];

    private final int maxFrameBytes;
    private final TcpMemoryBudget budget;
    private TcpMemoryBudget.Reservation reservation;
    private ByteBuf frame;
    private int matchedDelimiterBytes;
    private boolean stopped;

    StreamFrameDecoder(int maxFrameBytes) {
        this(maxFrameBytes, new TcpMemoryBudget(TcpMemoryBudget.Settings.defaults()));
    }

    StreamFrameDecoder(int maxFrameBytes, TcpMemoryBudget budget) {
        this.maxFrameBytes = requirePositive(maxFrameBytes);
        this.budget = budget;
    }

    static int requirePositive(int value) {
        if (value <= 0) throw new IllegalArgumentException("maxFrameBytes must be greater than zero");
        return value;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, ByteBuf input) {
        try {
            while (!stopped && ctx.channel().isActive() && input.isReadable()) {
                if (matchedDelimiterBytes == 0) {
                    scanBody(ctx, input);
                } else {
                    scanDelimiter(ctx, input);
                }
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

    private void scanBody(ChannelHandlerContext ctx, ByteBuf input) {
        int start = input.readerIndex();
        int remaining = maxFrameBytes - (frame == null ? 0 : frame.readableBytes());
        // Look at one byte beyond the budget to distinguish a delimiter from oversized data.
        int bytesToScan = input.readableBytes();
        if (bytesToScan > remaining) bytesToScan = remaining + 1;
        int marker = input.forEachByte(start, bytesToScan, FIND_DELIMITER_START);
        int bodyBytes = marker < 0 ? bytesToScan : marker - start;
        if (bodyBytes > 0) bufferFor(ctx, bodyBytes).writeBytes(input, bodyBytes);
        if (marker >= 0) {
            input.skipBytes(1);
            matchedDelimiterBytes = 1;
        }
    }

    private void scanDelimiter(ChannelHandlerContext ctx, ByteBuf input) {
        if (input.getByte(input.readerIndex()) != DELIMITER[matchedDelimiterBytes]) {
            // The first byte of <EOM> occurs only once in that delimiter. A mismatch
            // makes the saved prefix part of the body and restarts at the current byte.
            int prefix = matchedDelimiterBytes;
            matchedDelimiterBytes = 0;
            bufferFor(ctx, prefix).writeBytes(DELIMITER, 0, prefix);
            return;
        }
        input.skipBytes(1);
        if (++matchedDelimiterBytes == DELIMITER.length) {
            matchedDelimiterBytes = 0;
            ByteBuf complete = frame;
            frame = null;
            try (var completed = reservation) {
                reservation = null;
                if (complete != null) ctx.fireChannelRead(complete);
            }
        }
    }

    private ByteBuf bufferFor(ChannelHandlerContext ctx, int additionalBytes) {
        int buffered = frame == null ? 0 : frame.readableBytes();
        if (additionalBytes > maxFrameBytes - buffered) {
            throw new TooLongFrameException("Stream frame exceeds " + maxFrameBytes + " bytes");
        }
        if (reservation == null) reservation = budget.begin(ctx.channel(), false);
        frame = reservation.ensureCapacity(frame, buffered + additionalBytes, maxFrameBytes);
        return frame;
    }

    private void stop() {
        stopped = true;
        if (reservation != null) reservation.close();
        reservation = null;
        matchedDelimiterBytes = 0;
        ReferenceCountUtil.release(frame);
        frame = null;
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
