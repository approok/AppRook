package com.approok.core.async;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.*;
import com.approok.core.eventbus.*;
import com.approok.core.message.*;
import com.approok.core.socket.spi.*;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.worker.*;
import io.netty.channel.ChannelFuture;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class AsyncBoundaryCompletionTest {
    Context context;
    List<Handler<EventBusMessage>> replies = new ArrayList<>();

    @BeforeEach void setup() {
        AppRookConfig config = new AppRookConfig();
        config.setContextThreadCount(1); config.setWorkerThreadCount(1);
        context = new Context(config) {
            final EventBus bus = new EventBus(this, new EventBusConfig()) {
                @Override public void request(EventBusMessage message, boolean queue, boolean local, Handler<EventBusMessage> reply) {
                    replies.add(reply);
                }
            };
            @Override public EventBus eventBus() { return bus; }
        };
    }

    @AfterEach void cleanup() {
        context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
    }

    @Test void queueOperationsAcceptOnlyFirstEventBusResultInEitherOrder() {
        QueueManager manager = new QueueManager(context);
        for (boolean failureFirst : new boolean[] {false, true}) {
            replies.clear();
            List<Future<?>> results = List.of(manager.addQueueEntries("worker", new QueueEntryImpl()),
                    manager.removeQueueEntries("worker", new QueueEntryImpl()), manager.removeQueueEntries("worker"));
            Throwable failure = new IllegalStateException("remote queue failed");
            EventBusMessage good = new EventBusMessage("ok"); good.setStatus(AsyncMessageStatus.SUCCEEDED);
            EventBusMessage bad = new EventBusMessage(new TCPMessage(failure));
            for (int i = 0; i < results.size(); i++) {
                assertFalse(results.get(i).isComplated());
                Handler<EventBusMessage> callback = replies.get(i);
                assertDoesNotThrow(() -> callback.handle(failureFirst ? bad : good));
                assertDoesNotThrow(() -> callback.handle(failureFirst ? good : bad));
                assertEquals(failureFirst, results.get(i).failed());
                assertSame(failureFirst ? failure : null, results.get(i).cause());
            }
        }
    }

    @Test void directMessagingPreservesEmptySuccessAndIgnoresLateFailure() {
        Cluster cluster = new Cluster(); cluster.setContext(context);
        AtomicReference<Handler<AbstractInteractMessage>> callback = new AtomicReference<>();
        cluster.setCommunicationSpi(new CommunicationSpi(context, cluster, new CommunicationSpiConfig()) {
            @Override public ChannelFuture send(ClusterNode node, AbstractInteractMessage message, int timeout, Handler<AbstractInteractMessage> reply) {
                callback.set(reply); return null;
            }
        });
        Future<AbstractInteractMessage> result = new ClusterMessaging(cluster).send(new ClusterNode(), new TCPMessage(), 100);
        assertFalse(result.isComplated());
        TCPMessage response = new TCPMessage(); response.setPayload(null).setStatus(AsyncMessageStatus.SUCCEEDED);
        callback.get().handle(response);
        assertTrue(result.succeeded()); assertTrue(result.result().succeeded()); assertNull(result.result().getPayload());
        assertDoesNotThrow(() -> callback.get().handle(new TCPMessage(new IllegalStateException("late"))));
        assertTrue(result.succeeded()); assertNull(result.cause());
    }

    @Test void connectObserverExceptionCannotLeaveConnectFuturePending() {
        com.approok.core.socket.tcp.TCPMessageSocket socket = new com.approok.core.socket.tcp.TCPMessageSocket();
        try {
            var completion = new io.netty.channel.DefaultChannelPromise(socket, io.netty.util.concurrent.ImmediateEventExecutor.INSTANCE);
            var client = new com.approok.core.socket.tcp.TCPClient(context, new com.approok.core.socket.tcp.NetworkClientConfig());
            Throwable observerError = new IllegalStateException("connect observer failed");
            client.onConnected(ignored -> { throw (IllegalStateException) observerError; });
            var result = client.doConnect(new io.netty.bootstrap.Bootstrap() {
                @Override public ChannelFuture connect(String host, int port) { return completion; }
            }, com.approok.core.socket.SocketAddress.inetSocketAddress(1, "127.0.0.1"), 0);
            assertFalse(result.isComplated());
            completion.setSuccess();
            assertTrue(result.failed()); assertSame(observerError, result.cause());
        } finally { socket.unsafe().closeForcibly(); }
    }

    @Test void connectionFailureKeepsOriginalCauseWhenCloseObserverThrows() {
        com.approok.core.socket.tcp.TCPMessageSocket socket = new com.approok.core.socket.tcp.TCPMessageSocket();
        try {
            var completion = new io.netty.channel.DefaultChannelPromise(socket, io.netty.util.concurrent.ImmediateEventExecutor.INSTANCE);
            var client = new com.approok.core.socket.tcp.TCPClient(context, new com.approok.core.socket.tcp.NetworkClientConfig());
            client.onConnectionClosed(ignored -> { throw new IllegalStateException("close observer failed"); });
            var result = client.doConnect(new io.netty.bootstrap.Bootstrap() {
                @Override public ChannelFuture connect(String host, int port) { return completion; }
            }, com.approok.core.socket.SocketAddress.inetSocketAddress(1, "127.0.0.1"), 0);
            Throwable failure = new IllegalStateException("connection refused");
            completion.setFailure(failure);
            assertTrue(result.failed()); assertSame(failure, result.cause());
        } finally { socket.unsafe().closeForcibly(); }
    }
}
