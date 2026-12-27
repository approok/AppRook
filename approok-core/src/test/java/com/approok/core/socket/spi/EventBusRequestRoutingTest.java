package com.approok.core.socket.spi;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.Cluster;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.cluster.discovery.TCPDiscovery;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.security.AccessEntries;
import com.approok.core.security.AccessEntryValue;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.QueueCapacityMode;
import com.approok.core.type.TcpMessageCode;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelFuture;
import io.netty.channel.DefaultChannelPromise;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EventBusRequestRoutingTest {
    private static final String TOPIC = "inventory";
    private final Peer caller = new Peer("caller");
    private final Peer server = new Peer("server");
    private final List<EventBusMessage> replies = new ArrayList<>();
    private final List<String> delivered = new ArrayList<>();

    @BeforeEach void connect() {
        caller.connect(server);
        server.connect(caller);
    }

    @AfterEach void close() {
        caller.shutdown();
        server.shutdown();
    }

    @Test void remoteExceptionReturnsOneSanitizedFailureBeforeExpiry() {
        server.eventBus().consumer(TOPIC, message -> {
            throw new IllegalStateException("private handler detail");
        });
        caller.eventBus().requestNoneQueue(TOPIC, "query", replies::add);
        int beforeSweep = replies.size();
        caller.spi.mRequestQueue.values().forEach(pending -> pending.time = 0);
        caller.spi.expireRequests();
        assertEquals(1, replies.size());
        var failure = replies.getFirst();
        assertEquals(1, beforeSweep, () -> "Only received after the timeout sweep: " + failure.cause());
        assertEquals(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL, failure.getCode());
        assertTrue(failure.failed());
        assertEquals(TOPIC, failure.getTopic());
        assertNull(failure.getPayload());
        assertNotNull(failure.cause());
        assertFalse(failure.cause().toString().contains("private handler detail"));
        assertNull(failure.cause().getCause());
        assertEquals(0, failure.cause().getStackTrace().length);
        assertTrue(caller.spi.mRequestQueue.isEmpty());
        caller.spi.expireRequests();
        assertEquals(1, replies.size());
    }

    @Test void localOverloadCannotEvictAnAlreadyAcceptedRequest() {
        caller.eventBus().getConfig().setRequestQueueSize(1);
        var accepted = enqueue("accepted");
        var settings = caller.getAppRookConfig().getTcpMemory();
        try (var held = caller.tcpMemoryBudget().begin(caller.link, false)) {
            held.growTo(settings.totalBytes() - settings.reservedBytes());
            caller.eventBus().request(TOPIC, "rejected", replies::add);
            assertEquals(1, replies.size());
            assertEquals("OVERLOADED", replies.getFirst().cause().getMessage());
            assertEquals(List.of(accepted), new ArrayList<>(caller.eventBus().getQueue(TOPIC)));
            assertTrue(caller.spi.mRequestQueue.containsKey(accepted.getId()));
        }
        server.eventBus().consumer(TOPIC, this::echo);
        assertEquals(List.of("accepted"), delivered);
        assertEquals(2, replies.size());
        assertEquals("ok", bodyOf(replies.getLast()));
        assertTrue(caller.spi.mRequestQueue.isEmpty());
    }

    @Test void queuedRequestReceivesOneOverloadReplyAndDoesNotRunAfterRecovery() {
        var queued = enqueue("queued");
        var settings = server.getAppRookConfig().getTcpMemory();
        try (var held = server.tcpMemoryBudget().begin(server.link, false)) {
            held.growTo(settings.totalBytes() - settings.reservedBytes());
            server.eventBus().consumer(TOPIC, message -> {
                String body = bodyOf(message);
                if ("throw".equals(body)) throw new IllegalStateException("internal detail");
                delivered.add(body);
                message.replySuccess("ok");
            });
            assertTrue(delivered.isEmpty());
            assertEquals(1, replies.size());
            assertEquals(queued.getId(), replies.getFirst().getId());
            assertEquals("OVERLOADED", replies.getFirst().cause().getMessage());
            assertTrue(caller.eventBus().getQueue(TOPIC).isEmpty());
            assertTrue(caller.spi.mRequestQueue.isEmpty());
        }
        caller.eventBus().request(TOPIC, "throw", replies::add);
        assertEquals("Remote event bus consumer failed", replies.getLast().cause().getMessage());
        caller.eventBus().request(TOPIC, "new", replies::add);
        caller.spi.expireRequests();
        assertEquals(List.of("new"), delivered);
        assertEquals(3, replies.size());
        assertEquals(3, caller.replyFrames);
        assertEquals("ok", bodyOf(replies.getLast()));
        assertTrue(caller.spi.mRequestQueue.isEmpty());
    }

    @Test void defaultOverflowFailsOldestBeforeConsumerRegistration() {
        caller.eventBus().getConfig().setRequestQueueSize(2);
        var oldest = enqueue("oldest");
        enqueue("second");
        enqueue("third");
        assertOverflow(List.of(oldest), List.of("second", "third"));
    }

    @Test void holdExistingRejectsTheNewRequestWithoutDisturbingOlderOnes() {
        caller.eventBus().getConfig().setRequestQueueSize(2);
        caller.eventBus().getConfig().setQueueSizeMode(QueueCapacityMode.HOLD_EXISTING);
        enqueue("first");
        enqueue("second");
        var rejected = new EventBusMessage("third").setTopic(TOPIC);
        caller.eventBus().request(rejected, replies::add);
        assertOverflow(List.of(rejected), List.of("first", "second"));
    }

    @Test void clearAllFailsEveryEvictedRequestButPreservesTheNewOne() {
        caller.eventBus().getConfig().setRequestQueueSize(2);
        caller.eventBus().getConfig().setQueueSizeMode(QueueCapacityMode.CLEAR_ALL);
        var first = enqueue("first");
        var second = enqueue("second");
        enqueue("third");
        assertOverflow(List.of(first, second), List.of("third"));
    }

    private void assertOverflow(List<EventBusMessage> discarded, List<String> kept) {
        var queue = caller.eventBus().getQueue(TOPIC);
        assertEquals(caller.eventBus().getConfig().getQueueSizeMode(), queue.getCapacityMode());
        assertEquals(discarded.size(), replies.size(), "Overflow must be reported before a timeout sweep");
        for (int i = 0; i < discarded.size(); i++) {
            var failure = replies.get(i);
            assertTrue(failure.failed());
            assertEquals("QUEUE_FULL", failure.cause().getMessage());
            assertEquals(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL, failure.getCode());
            assertEquals(TOPIC, failure.getTopic());
            assertEquals(discarded.get(i).getId(), failure.getId());
            assertFalse(caller.spi.mRequestQueue.containsKey(failure.getId()));
        }
        assertEquals(kept.size(), caller.spi.mRequestQueue.size());
        assertEquals(kept, queue.stream().map(EventBusRequestRoutingTest::bodyOf).toList());
        server.eventBus().consumer(TOPIC, this::echo);
        assertEquals(kept, delivered);
        assertTrue(queue.isEmpty());
        assertTrue(caller.spi.mRequestQueue.isEmpty());
        caller.spi.expireRequests();
        assertEquals(discarded.size() + kept.size(), replies.size());
        assertTrue(replies.stream().skip(discarded.size()).allMatch(EventBusMessage::succeeded));
    }

    @Test void overflowCallbackCanEnqueueAgainAfterTheEntireBatchHasBeenDetached() {
        caller.eventBus().getConfig().setRequestQueueSize(2);
        caller.eventBus().getConfig().setQueueSizeMode(QueueCapacityMode.CLEAR_ALL);
        var first = new EventBusMessage("first").setTopic(TOPIC);
        var second = new EventBusMessage("second").setTopic(TOPIC);
        var replacement = new EventBusMessage("replacement").setTopic(TOPIC);
        replacement.setId(second.getId());
        caller.eventBus().request(first, failure -> {
            assertFalse(Thread.holdsLock(caller.eventBus().getQueue(TOPIC)));
            assertFalse(caller.spi.mRequestQueue.containsKey(second.getId()));
            replies.add(failure);
            caller.eventBus().request(replacement, replies::add);
        });
        caller.eventBus().request(second, replies::add);
        enqueue("third");
        assertEquals(2, replies.size());
        assertTrue(replies.stream().allMatch(EventBusMessage::failed));
        server.eventBus().consumer(TOPIC, this::echo);
        assertEquals(List.of("third", "replacement"), delivered);
        assertEquals(4, replies.size());
        assertTrue(caller.spi.mRequestQueue.isEmpty());
    }

    @Test void evictedRequestCannotCompleteAgainAfterASweepOrLateResponse() {
        caller.eventBus().getConfig().setRequestQueueSize(1);
        var first = enqueue("first");
        var stale = caller.spi.mRequestQueue.get(first.getId());
        enqueue("second");
        assertEquals(1, replies.size());
        assertEquals("QUEUE_FULL", replies.getFirst().cause().getMessage());
        stale.handle(new EventBusMessage("late").setTopic(TOPIC));
        caller.spi.mRequestQueue.values().forEach(request -> request.time = 0);
        caller.spi.expireRequests();
        assertEquals(2, replies.size());
        assertInstanceOf(CommTimeoutException.class, replies.getLast().cause());
        assertTrue(caller.spi.mRequestQueue.isEmpty());
        assertTrue(caller.eventBus().getQueue(TOPIC).isEmpty());
    }

    @Test void clearingTheQueueLeavesARequestAlreadyInTargetLookupAlone() {
        caller.eventBus().getConfig().setRequestQueueSize(1);
        caller.eventBus().getConfig().setQueueSizeMode(QueueCapacityMode.CLEAR_ALL);
        var started = enqueue("started");
        caller.holdNextLookup = true;
        server.eventBus().consumer(TOPIC, this::echo);
        assertNotNull(caller.heldLookup);
        server.eventBus().removeConsumer(TOPIC);
        var dropped = enqueue("dropped");
        enqueue("kept");
        assertTrue(caller.spi.mRequestQueue.containsKey(started.getId()));
        assertEquals(1, replies.size());
        assertEquals(dropped.getId(), replies.getFirst().getId());
        assertEquals("QUEUE_FULL", replies.getFirst().cause().getMessage());

        server.eventBus().getLocalConsumers().put(
                com.approok.core.eventbus.Consumer.create("restored", TOPIC, server.id()), this::echo);
        caller.spi.getMessageReceiveHandler().handle(caller.heldLookup);
        assertEquals(List.of("started", "kept"), delivered);
        assertEquals(3, replies.size());
        assertTrue(replies.stream().skip(1).allMatch(EventBusMessage::succeeded));
        assertTrue(caller.spi.mRequestQueue.isEmpty());
    }

    @Test void noCallbackStillReleasesTheEvictedRequest() {
        caller.eventBus().getConfig().setRequestQueueSize(1);
        var first = new EventBusMessage("first").setTopic(TOPIC);
        caller.eventBus().request(first, null);
        var next = enqueue("next");
        assertFalse(caller.spi.mRequestQueue.containsKey(first.getId()));
        caller.expire(next);
        assertEquals(1, replies.size());
        assertTrue(caller.spi.mRequestQueue.isEmpty());
        assertTrue(caller.eventBus().getQueue(TOPIC).isEmpty());
    }

    @Test void expiredRequestIsSkippedButNextLiveRequestReachesTheConsumer() {
        var stale = enqueue("stale");
        enqueue("live");
        caller.expire(stale);
        assertEquals(1, caller.eventBus().getQueue(TOPIC).size());
        server.eventBus().consumer(TOPIC, this::echo);
        assertOnlyLiveDelivered();
    }

    @Test void timeoutDuringLookupPreventsSendAndContinuesDraining() {
        var stale = enqueue("stale");
        enqueue("live");
        caller.holdNextLookup = true;
        server.eventBus().consumer(TOPIC, this::echo);
        assertNotNull(caller.heldLookup);
        caller.expire(stale);
        caller.spi.getMessageReceiveHandler().handle(caller.heldLookup);
        assertOnlyLiveDelivered();
    }

    @Test void expiredLookupCannotClaimAReplacementWithTheSameRequestId() {
        var stale = enqueue("stale");
        caller.holdNextLookup = true;
        server.eventBus().consumer(TOPIC, this::echo);
        caller.expire(stale);
        server.eventBus().removeConsumer(TOPIC);
        var replacement = new EventBusMessage("live").setTopic(TOPIC);
        replacement.setId(stale.getId());
        caller.eventBus().request(replacement, replies::add);
        assertTrue(caller.eventBus().getQueue(TOPIC).contains(replacement));
        server.eventBus().getLocalConsumers().put(
                com.approok.core.eventbus.Consumer.create("new", TOPIC, server.id()), this::echo);
        caller.spi.getMessageReceiveHandler().handle(caller.heldLookup);
        assertOnlyLiveDelivered();
    }

    @Test void elapsedDeadlineIsCheckedEvenBeforeTheNextTimeoutSweep() {
        var stale = enqueue("stale");
        caller.spi.mRequestQueue.get(stale.getId()).time = 0;
        server.eventBus().consumer(TOPIC, this::echo);
        caller.spi.expireRequests();
        assertTrue(delivered.isEmpty());
        assertEquals(1, replies.size());
        assertInstanceOf(CommTimeoutException.class, replies.getFirst().cause());
    }

    @Test void elapsedDeadlineDuringLookupDoesNotDependOnTheTimeoutSweep() {
        var stale = enqueue("stale");
        caller.holdNextLookup = true;
        server.eventBus().consumer(TOPIC, this::echo);
        caller.spi.mRequestQueue.get(stale.getId()).time = 0;
        caller.spi.getMessageReceiveHandler().handle(caller.heldLookup);
        caller.spi.expireRequests();
        assertTrue(delivered.isEmpty());
        assertEquals(1, replies.size());
        assertInstanceOf(CommTimeoutException.class, replies.getFirst().cause());
    }

    @Test void expiryAfterDispatchDoesNotCancelWorkOrDeliverALateReply() {
        var request = enqueue("started");
        var running = new AtomicReference<EventBusMessage>();
        server.eventBus().consumer(TOPIC, running::set);
        assertNotNull(running.get());
        caller.expire(request);
        running.get().replySuccess("done");
        assertEquals(1, replies.size());
        assertInstanceOf(CommTimeoutException.class, replies.getFirst().cause());
        assertTrue(running.get().succeeded());
    }

    @Test void firstReplyAndOneWayPublishNeverTriggerAnExtraFailureFrame() {
        var stream = new AtomicReference<EventBusMessage>();
        server.eventBus().consumer(TOPIC, message -> {
            String body = bodyOf(message);
            delivered.add(body);
            if ("terminal".equals(body)) message.replySuccess("ok");
            if ("stream".equals(body)) {
                stream.set(message);
                Buffer first = Buffer.buffer("first");
                try { message.reply(AsyncMessageStatus.SUCCEEDED, first, null, false); }
                finally { first.release(); }
            }
            throw new IllegalStateException("after dispatch");
        });
        caller.eventBus().request(TOPIC, "terminal", replies::add);
        caller.eventBus().request(TOPIC, "stream", replies::add);
        caller.eventBus().publish(TOPIC, "notification");
        assertEquals(List.of("terminal", "stream", "notification"), delivered);
        assertEquals(2, replies.size());
        assertTrue(replies.stream().allMatch(EventBusMessage::succeeded));
        assertEquals(2, caller.replyFrames);
        assertFalse(stream.get().isTerminated());
        stream.get().replySuccess("last");
        assertEquals(3, caller.replyFrames);
        assertEquals(2, replies.size(), "Remote request callbacks accept only the first response");
    }

    @Test void deniedSenderCannotReachTheThrowingHandler() {
        server.eventBus().getConfig().withAccessEntry(new AccessEntries());
        server.eventBus().consumer(TOPIC, this::echo);
        caller.eventBus().request(TOPIC, "denied", replies::add);
        assertTrue(delivered.isEmpty());
        assertEquals(1, replies.size());
        assertTrue(replies.getFirst().failed());
        assertTrue(replies.getFirst().cause().getMessage().contains("Access denied"));
    }

    private EventBusMessage enqueue(String body) {
        var request = new EventBusMessage(body).setTopic(TOPIC);
        caller.eventBus().request(request, replies::add);
        assertTrue(caller.spi.mRequestQueue.containsKey(request.getId()));
        assertTrue(caller.eventBus().getQueue(TOPIC).contains(request));
        return request;
    }

    private void echo(EventBusMessage request) {
        delivered.add(bodyOf(request));
        request.replySuccess("ok");
    }

    private static String bodyOf(EventBusMessage message) {
        Buffer body = message.getPayload();
        try { return body.toString(); }
        finally { body.release(); }
    }

    private void assertOnlyLiveDelivered() {
        assertEquals(List.of("live"), delivered);
        assertEquals(2, replies.size());
        assertInstanceOf(CommTimeoutException.class, replies.getFirst().cause());
        assertEquals("ok", bodyOf(replies.getLast()));
        assertTrue(caller.eventBus().getQueue(TOPIC).isEmpty());
        assertTrue(caller.spi.mRequestQueue.isEmpty());
    }

    // Real discovery probes, framing, dispatch, response correlation and expiry, with no external listener.
    private static final class Peer extends Context {
        final CommunicationSpi spi;
        final Link link = new Link();
        boolean holdNextLookup;
        AbstractInteractMessage heldLookup;
        int replyFrames;

        Peer(String name) {
            super(settings());
            setId(name);
            setName(name);
            setAttributes(Map.of());
            var cluster = new Cluster();
            cluster.setContext(this);
            cluster(cluster);
            cluster.setDiscoverySpi(new TCPDiscovery(this, new DiscoveryConfig().setDiscoveryType(DiscoveryType.TCP)));
            spi = new CommunicationSpi(this, cluster, new CommunicationSpiConfig());
            cluster.setCommunicationSpi(spi);
            eventBus = new EventBus(cluster, new EventBusConfig()) {{ initialized = true; }};
            link.setContext(this);
            link.handler(message -> {
                if (holdNextLookup && message.getCode() == TcpMessageCode.TCP_COM_EVENT_BUS_FOUND_CONSUMER) {
                    heldLookup = message;
                    holdNextLookup = false;
                    return;
                }
                if (message instanceof EventBusMessage) replyFrames++;
                spi.getMessageReceiveHandler().handle(message);
            });
        }

        void connect(Peer remote) {
            var peer = new ClusterNode();
            peer.setId(remote.id());
            peer.setName(remote.getName());
            peer.setComSocket(link);
            link.other = remote.link;
            cluster().setNodes(Map.of(peer.id(), peer));
            var allowed = new AccessEntries();
            allowed.add(AccessEntryValue.nodeName(peer.getName()));
            eventBus.getConfig().withAccessEntry(allowed);
        }

        void expire(EventBusMessage request) {
            spi.mRequestQueue.get(request.getId()).time = 0;
            spi.expireRequests();
        }

        void shutdown() {
            eventBus.close();
            link.dispose();
            getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
        }

        private static AppRookConfig settings() {
            var config = AppRookConfig.defaultConfig();
            config.setContextThreadCount(1);
            config.setWorkerThreadCount(1);
            return config;
        }
    }

    private static final class Link extends TCPMessageSocket {
        Link other;

        @Override public ChannelFuture writeAndFlush(Object frame) {
            var bytes = (ByteBuf) frame;
            try {
                var data = new byte[bytes.readableBytes()];
                bytes.readBytes(data);
                Buffer input = Buffer.buffer(data);
                try { other.internalInboundHandler.handle(input, 1); }
                finally { input.release(); }
                return new DefaultChannelPromise(this, ImmediateEventExecutor.INSTANCE).setSuccess();
            } finally {
                bytes.release();
            }
        }

        void dispose() {
            mBuffers.values().forEach(Buffer::release);
            mBuffers.clear();
            unsafe().closeForcibly();
        }
    }
}
