package com.approok.mqtt.broker;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.mqtt.MqttMessage;
import io.netty.util.ReferenceCountUtil;

/** Charges decoded packets before Netty can queue them on the serial store worker. */
final class MqttJournalAdmission extends ChannelInboundHandlerAdapter {
    private final MqttBrokerServer broker;
    private boolean rejected;

    MqttJournalAdmission(MqttBrokerServer broker) { this.broker = broker; }

    @Override public void channelRead(ChannelHandlerContext ctx, Object message) {
        if (!rejected && message instanceof MqttMessage packet && packet.decoderResult().isSuccess()
                && broker.admitPacket(MqttConnection.packetBytes(packet))) {
            ctx.fireChannelRead(message);
        } else {
            ReferenceCountUtil.release(message);
            if (!rejected) {
                rejected = true;
                ctx.close();
            }
        }
    }

    @Override public void channelReadComplete(ChannelHandlerContext ctx) {
        // The terminal MQTT handler has no read-complete work. Keep empty reads off the worker queue.
    }

    @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        rejected = true;
        ctx.close();
    }
}
