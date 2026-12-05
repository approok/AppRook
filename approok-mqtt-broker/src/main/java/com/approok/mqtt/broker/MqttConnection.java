package com.approok.mqtt.broker;

import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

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
        if (mqtt5) {
            switch (message.fixedHeader().messageType()) {
                case PINGREQ -> ping();
                case DISCONNECT -> handleMqtt5Disconnect(message);
                default -> disconnectMqtt5(MqttReasonCodes.Disconnect.IMPLEMENTATION_SPECIFIC_ERROR);
            }
            return;
        }
        switch (message.fixedHeader().messageType()) {
            case PINGREQ -> ping();
            case PUBLISH -> publish((MqttPublishMessage) message);
            case PUBACK -> acknowledge(((MqttMessageIdVariableHeader) message.variableHeader()).messageId());
            case SUBSCRIBE -> subscribe((MqttSubscribeMessage) message);
            case UNSUBSCRIBE -> unsubscribe((MqttUnsubscribeMessage) message);
            default -> disconnect(); // Includes normal DISCONNECT and an illegal second CONNECT.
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
            var attachment = broker.attach(clientId, true, this);
            if (attachment != null) {
                session = attachment.session();
                mqtt5 = true;
                configureKeepAlive(ctx, message.variableHeader().keepAliveTimeSeconds());
                var reply = Mqtt5Handshake.accepted(limits.maxPacketBytes());
                afterCommit(() -> {
                    if (closing || broker.unavailable()) return;
                    mqtt5ConnAckQueued = true;
                    writeResponse(reply);
                });
                return;
            }
            code = MqttConnectReturnCode.CONNECTION_REFUSED_SERVER_UNAVAILABLE_5;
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
            disconnect();
            return;
        }
        var response = MqttMessageBuilders.subAck().packetId(message.variableHeader().messageId());
        long before = broker.journalRevision();
        for (var filter : filters) {
            var topic = filter.topicFilter();
            var qos = filter.qualityOfService() == MqttQoS.AT_MOST_ONCE ? MqttQoS.AT_MOST_ONCE : MqttQoS.AT_LEAST_ONCE;
            response.addGrantedQos(exactTopic(topic) && session.subscribe(topic, qos) ? qos : MqttQoS.FAILURE);
        }
        // Keep the variable-sized reply covered by this packet's admission budget.
        if (before != broker.journalRevision() || broker.journalPending(requiredCommit)) broker.flushJournal();
        writeResponse(response.build());
    }

    private void unsubscribe(MqttUnsubscribeMessage message) {
        var topics = message.payload().topics();
        if (topics.isEmpty()) {
            disconnect();
            return;
        }
        topics.forEach(session::unsubscribe);
        respond(MqttMessageBuilders.unsubAck().packetId(message.variableHeader().messageId()).build());
    }

    private void publish(MqttPublishMessage message) {
        var header = message.fixedHeader();
        boolean reliable = header.qosLevel() == MqttQoS.AT_LEAST_ONCE;
        if ((!reliable && header.qosLevel() != MqttQoS.AT_MOST_ONCE) || header.isRetain() || (!reliable && header.isDup())
                || !exactTopic(message.variableHeader().topicName())) {
            disconnect();
            return;
        }
        int incomingId = message.variableHeader().packetId();
        broker.publish(message, packetBytes(message), reliable ? accepted -> {
            if (closing || broker.unavailable()) return;
            if (accepted) respond(MqttMessageBuilders.pubAck().packetId(incomingId).build());
            else disconnect();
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

    private void acknowledge(int packetId) {
        if (session.acknowledge(packetId)) requiredCommit = broker.journalRevision();
    }

    private void ping() {
        if (broker.journalPending(requiredCommit)) respond(MqttMessage.PINGRESP);
        else writeResponse(MqttMessage.PINGRESP);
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
        if (closing || writing || broker.unavailable() || !channel.isWritable()) return;
        while (!outgoing.isEmpty()) {
            var delivery = outgoing.removeFirst();
            if (!delivery.hasPayload()) continue;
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

    private void detach() {
        if (session == null) return;
        session.detach(this);
        broker.detach(clientId, this);
        session = null;
        outgoing.clear();
    }

    void replaced() {
        if (mqtt5) disconnectMqtt5(MqttReasonCodes.Disconnect.SESSION_TAKEN_OVER);
        else disconnect();
    }

    private void handleMqtt5Disconnect(MqttMessage message) {
        if (message.variableHeader() instanceof MqttReasonCodeAndPropertiesVariableHeader header
                && header.properties().getProperty(MqttProperties.SESSION_EXPIRY_INTERVAL)
                        instanceof MqttProperties.IntegerProperty expiry
                && expiry.value() != 0) {
            disconnectMqtt5(MqttReasonCodes.Disconnect.PROTOCOL_ERROR);
            return;
        }
        disconnect();
    }

    private void disconnectMqtt5(MqttReasonCodes.Disconnect code) {
        if (!mqtt5ConnAckQueued) {
            disconnect();
            return;
        }
        closing = true;
        detach();
        context.writeAndFlush(MqttMessageBuilders.disconnect().reasonCode(code.byteValue()).build())
                .addListener(ChannelFutureListener.CLOSE);
    }

    void disconnect() {
        closing = true;
        detach();
        channel.close();
    }

    @Override public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        closing = true;
        detach();
        super.channelInactive(ctx);
    }

    @Override public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        closing = true;
        ctx.close();
    }

    private static boolean exactTopic(String topic) {
        return !topic.isEmpty() && topic.indexOf('+') < 0 && topic.indexOf('#') < 0;
    }

    static int packetBytes(MqttMessage message) {
        int remaining = message.fixedHeader().remainingLength();
        int bytes = 2 + remaining;
        for (int n = remaining; n >= 128; n /= 128) bytes++;
        return bytes;
    }
}
