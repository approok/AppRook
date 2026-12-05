package com.approok.mqtt.broker;

import static io.netty.handler.codec.mqtt.MqttProperties.*;

import java.util.List;

import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.ByteToMessageDecoder;
import io.netty.handler.codec.MessageToMessageDecoder;
import io.netty.handler.codec.mqtt.MqttConnectMessage;
import io.netty.util.AttributeKey;

/** Checks the first CONNECT's property occurrences before the codec collapses duplicate singleton properties. */
final class Mqtt5ConnectProperties extends ByteToMessageDecoder {
    private static final AttributeKey<Boolean> INVALID = AttributeKey.valueOf(Mqtt5ConnectProperties.class, "invalid");
    private static final int INCOMPLETE = -1;
    private static final int MALFORMED = -2;
    private static final int CONNECT_FIELDS_BYTES = 10;
    private final int maxPacketBytes;

    Mqtt5ConnectProperties(int maxPacketBytes) {
        this.maxPacketBytes = maxPacketBytes;
    }

    static boolean invalid(Channel channel) {
        return Boolean.TRUE.equals(channel.attr(INVALID).getAndSet(null));
    }

    @Override protected void decode(ChannelHandlerContext ctx, ByteBuf input, List<Object> output) {
        var frame = input.duplicate();
        if (frame.readUnsignedByte() == 0x10) {
            int length = variableInteger(frame);
            if (length == INCOMPLETE) return;
            int headerBytes = frame.readerIndex() - input.readerIndex();
            if (length > CONNECT_FIELDS_BYTES && length <= maxPacketBytes - headerBytes) {
                // MQTT protocol name (length and four bytes), followed by the protocol level.
                if (frame.readableBytes() < 7) return;
                if (frame.getUnsignedByte(frame.readerIndex() + 6) == 5) {
                    if (frame.readableBytes() < length) return;
                    frame = frame.readSlice(length);
                    frame.skipBytes(CONNECT_FIELDS_BYTES);
                    if (overlong(length, headerBytes - 1) || !validProperties(frame)) {
                        ctx.channel().attr(INVALID).set(true);
                    }
                }
            }
        }
        output.add(input.readRetainedSlice(input.readableBytes()));
        ctx.pipeline().remove(this);
    }

    private static boolean validProperties(ByteBuf frame) {
        try {
            int start = frame.readerIndex();
            int length = variableInteger(frame);
            if (length < 0 || overlong(length, frame.readerIndex() - start)) return false;
            var properties = frame.readSlice(length);
            long seen = 0;
            while (properties.isReadable()) {
                int id = properties.readUnsignedByte();
                if (id >= Long.SIZE) return false;
                long bit = 1L << id;
                if (id != USER_PROPERTY && (seen & bit) != 0) return false;
                seen |= bit;
                switch (id) {
                    case SESSION_EXPIRY_INTERVAL, MAXIMUM_PACKET_SIZE -> properties.skipBytes(4);
                    case RECEIVE_MAXIMUM, TOPIC_ALIAS_MAXIMUM -> properties.skipBytes(2);
                    case REQUEST_RESPONSE_INFORMATION, REQUEST_PROBLEM_INFORMATION -> properties.skipBytes(1);
                    case AUTHENTICATION_METHOD, AUTHENTICATION_DATA -> skipLengthPrefixed(properties);
                    case USER_PROPERTY -> {
                        skipLengthPrefixed(properties);
                        skipLengthPrefixed(properties);
                    }
                    default -> { return false; }
                }
            }
            return true;
        } catch (IndexOutOfBoundsException truncated) {
            return false;
        }
    }

    private static void skipLengthPrefixed(ByteBuf properties) {
        properties.skipBytes(properties.readUnsignedShort());
    }

    private static int variableInteger(ByteBuf input) {
        int value = 0;
        for (int shift = 0; shift < 28; shift += 7) {
            if (!input.isReadable()) return INCOMPLETE;
            int next = input.readUnsignedByte();
            value |= (next & 0x7f) << shift;
            if (next < 128) return value;
        }
        return MALFORMED;
    }

    private static boolean overlong(int value, int bytes) {
        return bytes > 1 && value < (1 << (7 * (bytes - 1)));
    }

    /** Close on the I/O loop when another CONNECT could affect queued responses' wire version. */
    static final class SingleConnect extends MessageToMessageDecoder<MqttConnectMessage> {
        private boolean seen;

        @Override protected void decode(ChannelHandlerContext ctx, MqttConnectMessage connect, List<Object> output) {
            if (seen) {
                ctx.close();
                return;
            }
            seen = true;
            output.add(connect);
        }
    }
}
