package com.approok.mqtt.broker;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.netty.buffer.ByteBufUtil;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.handler.codec.mqtt.*;
import io.netty.handler.timeout.ReadTimeoutHandler;

/** MQTT connection with 3.1.1 delivery and opt-in MQTT 5 negotiation. */
final class MqttConnection extends SimpleChannelInboundHandler<MqttMessage> {
    private final MqttBrokerServer broker;
    private final MqttBrokerConfig.Limits limits;
    private final ArrayDeque<MqttSession.Delivery> outgoing = new ArrayDeque<>();
    private MqttSession session;
    private boolean writing;
    private Channel channel;
    private ChannelHandlerContext context;
    private String clientId;
    private boolean closing;
    private boolean mqtt5;
    private boolean mqtt5ConnAckQueued;
    private int mqtt5OutboundPacketLimit;
    private int mqtt5ReceiveMaximum;
    private int mqtt5InFlight;
    private long requiredCommit;

    MqttSession session() { return session; }

    MqttConnection(MqttBrokerServer broker, MqttBrokerConfig.Limits limits) {
        this.broker = broker;
        this.limits = limits;
    }

    @Override public void channelActive(ChannelHandlerContext ctx) throws Exception {
        context = ctx;
        channel = ctx.channel();
        super.channelActive(ctx);
    }

    @Override protected void channelRead0(ChannelHandlerContext ctx, MqttMessage message) {
        if (!broker.usesJournalWorker()) {
            process(ctx, message);
            return;
        }
        try {
            if (!broker.unavailable()) process(ctx, message);
        } finally {
            broker.releasePacket(packetBytes(message));
        }
    }

    @Override public void handlerRemoved(ChannelHandlerContext ctx) throws Exception {
        if (broker.usesJournalWorker()) broker.releaseJournalConnection();
        super.handlerRemoved(ctx);
    }

    private void process(ChannelHandlerContext ctx, MqttMessage message) {
        if (closing) return;
        if (!message.decoderResult().isSuccess() || packetBytes(message) > limits.maxPacketBytes()) {
            disconnect();
            return;
        }
        if (clientId == null) {
            if (message instanceof MqttConnectMessage connect) connect(ctx, connect);
            else disconnect();
            return;
        }
        switch (message.fixedHeader().messageType()) {
            case PINGREQ -> ping();
            case PUBLISH -> publish((MqttPublishMessage) message);
            case PUBACK -> acknowledge((MqttMessageIdVariableHeader) message.variableHeader());
            case SUBSCRIBE -> subscribe((MqttSubscribeMessage) message);
            case UNSUBSCRIBE -> unsubscribe((MqttUnsubscribeMessage) message);
            case DISCONNECT -> {
                if (mqtt5) handleMqtt5Disconnect(message);
                else disconnect();
            }
            default -> {
                if (mqtt5) disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
                else disconnect();
            }
        }
    }

    private void connect(ChannelHandlerContext ctx, MqttConnectMessage message) {
        var header = message.variableHeader();
        if (header.version() == 5 && broker.mqtt5Enabled()) {
            connectMqtt5(ctx, message);
            return;
        }
        var code = MqttConnectReturnCode.CONNECTION_ACCEPTED;
        if (header.version() != 4) {
            code = header.version() == 5 ? MqttConnectReturnCode.CONNECTION_REFUSED_UNSUPPORTED_PROTOCOL_VERSION
                    : MqttConnectReturnCode.CONNECTION_REFUSED_UNACCEPTABLE_PROTOCOL_VERSION;
        } else if (header.hasUserName() || header.hasPassword()) {
            code = MqttConnectReturnCode.CONNECTION_REFUSED_NOT_AUTHORIZED;
        } else if (!header.isCleanSession() && message.payload().clientIdentifier().isEmpty()) {
            code = MqttConnectReturnCode.CONNECTION_REFUSED_IDENTIFIER_REJECTED;
        } else if (header.isWillFlag()) {
            code = MqttConnectReturnCode.CONNECTION_REFUSED_SERVER_UNAVAILABLE;
        }

        MqttBrokerServer.Attachment attachment = null;
        if (code == MqttConnectReturnCode.CONNECTION_ACCEPTED) {
            clientId = message.payload().clientIdentifier();
            if (clientId.isEmpty()) clientId = UUID.randomUUID().toString();
            attachment = broker.attach(clientId, header.isCleanSession(), this);
            if (attachment == null) code = MqttConnectReturnCode.CONNECTION_REFUSED_SERVER_UNAVAILABLE;
        }
        var reply = MqttMessageBuilders.connAck().returnCode(code).sessionPresent(attachment != null && attachment.present()).build();
        if (attachment == null) {
            closing = true;
            ctx.writeAndFlush(reply).addListener(ChannelFutureListener.CLOSE);
            return;
        }
        session = attachment.session();
        configureKeepAlive(ctx, header.keepAliveTimeSeconds());
        respond(reply);
        outgoing.addAll(session.pending());
        sendNext();
    }

    private void connectMqtt5(ChannelHandlerContext ctx, MqttConnectMessage message) {
        long maximumPacketSize = Mqtt5Handshake.maximumPacketSize(message.variableHeader().properties());
        var code = Mqtt5Handshake.validate(message, Mqtt5ConnectProperties.invalid(channel));
        if (code == MqttConnectReturnCode.CONNECTION_ACCEPTED) {
            clientId = message.payload().clientIdentifier();
            var header = message.variableHeader();
            long expirySeconds = Mqtt5Handshake.sessionExpiry(header.properties());
            var attachment = broker.attachMqtt5(clientId, header.isCleanSession(), expirySeconds, this);
            if (attachment != null) {
                session = attachment.session();
                mqtt5 = true;
                mqtt5OutboundPacketLimit = (int) Math.min(maximumPacketSize, limits.maxPacketBytes());
                mqtt5ReceiveMaximum = Mqtt5Handshake.receiveMaximum(message.variableHeader().properties());
                configureKeepAlive(ctx, message.variableHeader().keepAliveTimeSeconds());
                var reply = Mqtt5Handshake.accepted(limits.maxPacketBytes(), attachment.present());
                afterCommit(() -> {
                    if (closing || broker.unavailable()) return;
                    mqtt5ConnAckQueued = true;
                    writeResponse(reply);
                });
                outgoing.addAll(session.pending());
                sendNext();
                return;
            }
            code = MqttConnectReturnCode.CONNECTION_REFUSED_QUOTA_EXCEEDED;
        }
        closing = true;
        if (maximumPacketSize != 0 && maximumPacketSize < Mqtt5Handshake.REFUSAL_PACKET_BYTES) {
            ctx.close();
        } else {
            ctx.writeAndFlush(MqttMessageBuilders.connAck().returnCode(code).build())
                    .addListener(ChannelFutureListener.CLOSE);
        }
    }

    private static void configureKeepAlive(ChannelHandlerContext ctx, int seconds) {
        if (seconds == 0) ctx.pipeline().remove("deadline");
        else ctx.pipeline().replace("deadline", "deadline", new ReadTimeoutHandler(seconds * 1500L, TimeUnit.MILLISECONDS));
    }

    private void subscribe(MqttSubscribeMessage message) {
        var filters = message.payload().topicSubscriptions();
        if (filters.isEmpty()) {
            if (mqtt5) disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
            else disconnect();
            return;
        }
        if (mqtt5) {
            var error = Mqtt5Delivery.subscribeError(message);
            if (error != null) {
                disconnectMqtt5(error);
                return;
            }
            if (!acknowledgementFits(filters.size())) return;
        }
        var response = MqttMessageBuilders.subAck().packetId(message.variableHeader().messageId());
        long before = broker.journalRevision();
        for (var filter : filters) {
            var topic = filter.topicFilter();
            var qos = filter.qualityOfService() == MqttQoS.AT_MOST_ONCE ? MqttQoS.AT_MOST_ONCE : MqttQoS.AT_LEAST_ONCE;
            boolean supported = exactTopic(topic) && (!mqtt5 || !filter.option().isNoLocal());
            response.addGrantedQos(supported && session.subscribe(topic, qos) ? qos : MqttQoS.FAILURE);
        }
        // Keep the variable-sized reply covered by this packet's admission budget.
        if (before != broker.journalRevision() || broker.journalPending(requiredCommit)) broker.flushJournal();
        writeResponse(response.build());
    }

    private void unsubscribe(MqttUnsubscribeMessage message) {
        var topics = message.payload().topics();
        if (topics.isEmpty()) {
            if (mqtt5) disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
            else disconnect();
            return;
        }
        var response = MqttMessageBuilders.unsubAck().packetId(message.variableHeader().messageId());
        if (mqtt5) {
            if (!Mqtt5Delivery.onlyUserProperties(message.idAndPropertiesVariableHeader().properties())) {
                disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
                return;
            }
            if (!acknowledgementFits(topics.size())) return;
            long before = broker.journalRevision();
            for (String topic : topics) {
                var code = session.unsubscribe(topic) ? MqttReasonCodes.UnsubAck.SUCCESS
                        : MqttReasonCodes.UnsubAck.NO_SUBSCRIPTION_EXISTED;
                response.addReasonCode((short) Byte.toUnsignedInt(code.byteValue()));
            }
            if (before != broker.journalRevision() || broker.journalPending(requiredCommit)) broker.flushJournal();
            writeResponse(response.build());
        } else {
            topics.forEach(session::unsubscribe);
            respond(response.build());
        }
    }

    private boolean acknowledgementFits(int reasonCodes) {
        // Packet Identifier, zero Property Length, and one reason code per filter.
        if (wireBytes(3 + reasonCodes) <= mqtt5OutboundPacketLimit) return true;
        disconnectMqtt5(MqttReasonCodes.Disconnect.PACKET_TOO_LARGE);
        return false;
    }

    private void publish(MqttPublishMessage message) {
        var header = message.fixedHeader();
        boolean reliable = header.qosLevel() == MqttQoS.AT_LEAST_ONCE;
        if (mqtt5) {
            var error = Mqtt5Delivery.publishError(message);
            if (error != null) {
                disconnectMqtt5(error);
                return;
            }
        } else if ((!reliable && header.qosLevel() != MqttQoS.AT_MOST_ONCE) || header.isRetain() || (!reliable && header.isDup())
                || !exactTopic(message.variableHeader().topicName())) {
            disconnect();
            return;
        }
        int incomingId = message.variableHeader().packetId();
        broker.publish(message, packetBytes(message), reliable ? accepted -> {
            if (closing || broker.unavailable()) return;
            if (accepted) respond(MqttMessageBuilders.pubAck().packetId(incomingId).build());
            else if (mqtt5) {
                // A quota failure can occur after delivery to other recipients.
                disconnectMqtt5(MqttReasonCodes.Disconnect.QUOTA_EXCEEDED);
            } else disconnect();
        } : null);
    }

    private void respond(MqttMessage message) {
        afterCommit(() -> writeResponse(message));
    }

    private void writeResponse(MqttMessage message) {
        if (!closing && !broker.unavailable())
            context.writeAndFlush(message).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
    }

    private void afterCommit(Runnable response) {
        requiredCommit = broker.journalRevision();
        broker.afterJournalCommit(response);
    }

    private void acknowledge(MqttMessageIdVariableHeader header) {
        if (mqtt5 && header instanceof MqttPubReplyMessageVariableHeader reply && !Mqtt5Delivery.validPubAck(reply)) {
            disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
            return;
        }
        if (!session.acknowledge(header.messageId(), mqtt5)) return;
        if (session.stored()) requiredCommit = broker.journalRevision();
        if (mqtt5) {
            mqtt5InFlight--;
            sendNext();
        }
    }

    private void ping() {
        if (broker.journalPending(requiredCommit)) respond(MqttMessage.PINGRESP);
        else writeResponse(MqttMessage.PINGRESP);
    }

    int deliveryBytes(MqttPublishMessage message, boolean reliable, int admittedBytes) {
        if (!mqtt5) return admittedBytes;
        int bytes = mqtt5PublishBytes(message.variableHeader().topicName(), message.payload().readableBytes(), reliable);
        return bytes <= mqtt5OutboundPacketLimit ? bytes : 0;
    }

    private static int mqtt5PublishBytes(String topic, int payloadBytes, boolean reliable) {
        return wireBytes(3 + ByteBufUtil.utf8Bytes(topic) + (reliable ? 2 : 0) + payloadBytes);
    }

    void sendAtMostOnce(MqttPublishMessage message) {
        // Keep control responses ahead of this payload without retaining it in the commit queue.
        if (closing || !channel.isWritable()) return;
        if (broker.journalPending(requiredCommit)) broker.flushJournal();
        if (!closing && !broker.unavailable() && channel.isWritable()) {
            var header = new MqttFixedHeader(MqttMessageType.PUBLISH, false, MqttQoS.AT_MOST_ONCE, false, 0);
            var topic = new MqttPublishVariableHeader(message.variableHeader().topicName(), -1);
            context.writeAndFlush(new MqttPublishMessage(header, topic, message.payload().retainedDuplicate()))
                    .addListener(result -> { if (result.isSuccess()) broker.publicationWritten(0); })
                    .addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
        }
    }

    void enqueue(MqttSession.Delivery delivery) {
        outgoing.addLast(delivery);
        sendNext();
    }

    private void sendNext() {
        if (closing || writing || broker.unavailable() || !channel.isWritable()
                || (mqtt5 && mqtt5InFlight >= mqtt5ReceiveMaximum)) return;
        while (!outgoing.isEmpty()) {
            var delivery = outgoing.removeFirst();
            if (!delivery.hasPayload()) continue;
            if (mqtt5 && mqtt5PublishBytes(delivery.topic(), delivery.payloadBytes(), true) > mqtt5OutboundPacketLimit) {
                session.complete(delivery);
                if (session.stored()) requiredCommit = broker.journalRevision();
                continue;
            }
            writing = true;
            try {
                session.markSending(delivery);
            } catch (IllegalStateException failure) {
                if (broker.unavailable()) return;
                throw failure;
            }
            afterCommit(() -> writeDelivery(delivery));
            return;
        }
    }

    private void writeDelivery(MqttSession.Delivery delivery) {
        if (closing || broker.unavailable()) return;
        if (!delivery.hasPayload()) {
            writeFinished();
            return;
        }
        if (mqtt5) mqtt5InFlight++;
        context.writeAndFlush(delivery.nextPacket()).addListener(result -> {
            if (!result.isSuccess()) disconnect();
            else {
                broker.publicationWritten(1);
                writeFinished();
            }
        });
    }

    private void writeFinished() {
        writing = false;
        if (!outgoing.isEmpty()) context.executor().execute(this::sendNext);
    }

    @Override public void channelWritabilityChanged(ChannelHandlerContext ctx) throws Exception {
        if (channel != null) sendNext();
        super.channelWritabilityChanged(ctx);
    }

    private void detach(boolean takeover, Long expiryOverride) {
        if (session == null) return;
        var departing = session;
        session = null;
        outgoing.clear();
        departing.detach(this);
        broker.detach(clientId, this, departing, takeover, expiryOverride);
    }

    void replaced() {
        closing = true;
        detach(true, null);
        if (mqtt5 && mqtt5ConnAckQueued) writeClosingReason(MqttReasonCodes.Disconnect.SESSION_TAKEN_OVER);
        else channel.close();
    }

    private void handleMqtt5Disconnect(MqttMessage message) {
        Long expiryOverride = null;
        if (message.variableHeader() instanceof MqttReasonCodeAndPropertiesVariableHeader header) {
            var properties = header.properties();
            if (!Mqtt5Handshake.validDisconnectProperties(properties, message.fixedHeader().remainingLength())) {
                disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
                return;
            }
            if (properties.getProperty(MqttProperties.SESSION_EXPIRY_INTERVAL)
                    instanceof MqttProperties.IntegerProperty expiry) {
                expiryOverride = Integer.toUnsignedLong(expiry.value());
                if (session.expirySeconds() == 0 && expiryOverride != 0) {
                    disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
                    return;
                }
            }
        }
        closing = true;
        long before = broker.journalRevision();
        detach(false, expiryOverride);
        if (broker.journalRevision() == before) channel.close();
        else broker.afterJournalCommit(channel::close);
    }

    private void disconnectMqtt5(MqttReasonCodes.Disconnect code) {
        if (!mqtt5ConnAckQueued) {
            disconnect();
            return;
        }
        closing = true;
        detach(false, null);
        writeClosingReason(code);
    }

    private void writeClosingReason(MqttReasonCodes.Disconnect code) {
        context.writeAndFlush(MqttMessageBuilders.disconnect().reasonCode(code.byteValue()).build())
                .addListener(ChannelFutureListener.CLOSE);
    }

    void endSessionOnShutdown() {
        closing = true;
        detach(false, null);
    }

    void disconnect() {
        endSessionOnShutdown();
        channel.close();
    }

    @Override public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        endSessionOnShutdown();
        super.channelInactive(ctx);
    }

    @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        closing = true;
        ctx.close();
    }

    static boolean exactTopic(String topic) {
        return !topic.isEmpty() && topic.indexOf('+') < 0 && topic.indexOf('#') < 0;
    }

    static int packetBytes(MqttMessage message) {
        return wireBytes(message.fixedHeader().remainingLength());
    }

    private static int wireBytes(int remaining) {
        int bytes = 2 + remaining;
        for (int n = remaining; n >= 128; n /= 128) bytes++;
        return bytes;
    }
}
