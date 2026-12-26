package com.approok.core.eventbus;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import com.approok.core.security.AccessEntries;
import com.approok.core.security.AccessEntryValue;
import com.approok.core.socket.spi.CommunicationSpi;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.socket.tcp.TcpMemoryBudget;
import com.approok.core.type.TcpMessageCode;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.ReferenceCountUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EventBusAdmissionTest {
    private static final String TOPIC = "readiness";
    private final EmbeddedChannel data = new EmbeddedChannel();
    private final AtomicInteger deliveries = new AtomicInteger();
    private final ArrayList<AbstractInteractMessage> replies = new ArrayList<>();
    private Context context;
    private EventBus bus;
    private TcpMemoryBudget.Reservation held;
    private final TCPMessageSocket socket = new TCPMessageSocket() {
        @Override public ChannelFuture writeAndFlush(Object frame) {
            var buf = (ByteBuf) frame;
            try {
                var bytes = new byte[buf.readableBytes()];
                buf.readBytes(bytes);
                var body = com.approok.core.buffer.Buffer.buffer(bytes);
                try { internalInboundHandler.handle(body, 1); }
                finally { body.release(); }
            } finally { ReferenceCountUtil.release(frame); }
            return newSucceededFuture();
        }
    };

    @BeforeEach void start() {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        config.setTcpMemory(new TcpMemoryBudget.Settings(null, 64L, 16L, null, null, null));
        context = new Context(config) {};
        context.setId("server");
        context.setName("server");
        var cluster = new Cluster();
        cluster.setContext(context);
        var peer = new ClusterNode();
        peer.setId("sender");
        peer.setName("sender");
        cluster.setNodes(Map.of(peer.id(), peer));
        context.cluster(cluster);
        var rules = new AccessEntries();
        rules.add(AccessEntryValue.nodeName(peer.getName()));
        bus = new EventBus(cluster, new EventBusConfig().withAccessEntry(rules)) {{ initialized = true; }};
        bus.getLocalConsumers().put(Consumer.create("probe", TOPIC, context.id()), message -> {
            deliveries.incrementAndGet();
            if (!message.isOneWay()) message.replySuccess("ok");
        });
        socket.setContext(context);
        socket.handler(replies::add);
        held = context.tcpMemoryBudget().begin(data, false);
        held.growTo(48);
    }

    @AfterEach void close() {
        held.close();
        data.finishAndReleaseAll();
        socket.unsafe().closeForcibly();
        bus.close();
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
    }

    @Test void failsOnceWithoutQueueingThenRecovers() {
        bus.request(TOPIC, "first", replies::add);
        assertEquals(1, replies.size());
        assertEquals("OVERLOADED", replies.getFirst().cause().getMessage());
        assertNull(bus.getQueue(TOPIC));
        assertEquals(0, deliveries.get());
        held.close();
        bus.requestNoneQueue(TOPIC, "next", replies::add);
        assertEquals(2, replies.size());
        assertTrue(replies.getLast().succeeded());
        assertEquals(1, deliveries.get());
    }

    @Test void accessDenialPrecedesOverloadAndPublishNeverGetsAReply() {
        inbound("unknown", false);
        inbound("sender", false);
        inbound("sender", true);
        assertEquals(2, replies.size());
        assertTrue(replies.getFirst().cause().getMessage().contains("Access denied"));
        assertEquals(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL, replies.getLast().getCode());
        assertEquals("OVERLOADED", replies.getLast().cause().getMessage());
        assertEquals(0, replies.getLast().cause().getStackTrace().length);
        assertEquals(1, deliveries.get());
    }

    @Test void directTcpRequestsUseTheExistingFailureEnvelope() {
        var request = new TCPMessage().setNodeId("sender").setCode(TcpMessageCode.TCP_COM_REQUEST);
        request.setSocket(socket);
        new CommunicationSpi(context, context.cluster(), new CommunicationSpiConfig())
                .getMessageReceiveHandler().handle(request);
        assertEquals(1, replies.size());
        assertEquals(TcpMessageCode.TCP_COM_RESPONSE, replies.getFirst().getCode());
        assertEquals(request.getId(), replies.getFirst().getId());
        assertEquals("OVERLOADED", replies.getFirst().cause().getMessage());
    }

    private void inbound(String sender, boolean oneWay) {
        var message = new EventBusMessage("body").setTopic(TOPIC);
        message.oneWay(oneWay);
        message.setNodeId(sender).setSocket(socket);
        bus.getEventBusComMessageHandler().messageReceived(message);
    }
}
