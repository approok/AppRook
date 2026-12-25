package com.approok.core.eventbus;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.SecurityProfile;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommTimeoutException;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.AsyncMessageStatus;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.TcpMessageCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class EventBusLocalRequestTest {
    private static final String TOPIC = "quotes";
    private static final String TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-cafebabecafebabe-01";
    private static final int TIMEOUT_MILLIS = 250;
    private EventBusApplication app;

    @Test
    void missingLocalConsumerFailsBothRequestModesWithoutDiscovery() throws Exception {
        start(false);
        var bus = app.eventBus();
        var results = new CopyOnWriteArrayList<EventBusMessage>();
        assertAll(
                () -> bus.request(TOPIC, "queued", results::add),
                () -> bus.requestNoneQueue(TOPIC, "immediate", results::add),
                () -> bus.request(new EventBusMessage("select").setTopic(TOPIC), true, false, results::add),
                () -> bus.request(TOPIC, "unobserved", null));
        assertEquals(3, results.size());
        for (var result : results) {
            assertTrue(result.failed());
            assertInstanceOf(IllegalStateException.class, result.cause());
            assertEquals(TOPIC, result.getTopic());
        }
        assertNull(bus.getQueue(TOPIC));
    }

    @Test
    void nonPreferredLocalConsumerIsStillTheOnlyTargetWithoutACluster() throws Exception {
        start(false);
        var bus = app.eventBus();
        var results = new CopyOnWriteArrayList<EventBusMessage>();
        bus.consumer(TOPIC, message -> message.replySuccess("local"));
        bus.request(new EventBusMessage("select").setTopic(TOPIC), false, false, results::add);
        assertEquals(1, results.size());
        Buffer payload = results.getFirst().getPayload();
        try { assertEquals("local", payload.toString()); }
        finally { payload.release(); }
        var failure = new IllegalStateException("local error");
        bus.consumer("broken", message -> { throw failure; });
        assertSame(failure, assertThrows(IllegalStateException.class,
                () -> bus.request("broken", "query", results::add)));
        assertEquals(1, results.size());
    }

    @Test
    void timesOutOnceWhenPreferringTheLocalConsumer() throws Exception {
        verifyLocalTimeout(true);
    }

    @Test
    void timesOutOnceWhenTargetSelectionFindsTheLocalConsumer() throws Exception {
        verifyLocalTimeout(false);
    }

    private void verifyLocalTimeout(boolean preferLocal) throws Exception {
        start(!preferLocal);
        var bus = app.eventBus();
        bus.getConfig().setTimeout(TIMEOUT_MILLIS);
        var caller = app.getContextEventLoopGroup().next();
        var worker = app.getWorkerEventLoopGroup().next();
        var delivered = new CompletableFuture<EventBusMessage>();
        var releaseReply = new CompletableFuture<Void>();
        var lateReplyAttempt = new CompletableFuture<Void>();
        var firstReply = new CompletableFuture<ObservedReply>();
        var callbacks = new AtomicInteger();
        bus.consumer(TOPIC, message -> {
            releaseReply.thenRunAsync(() -> message.replySuccess("late"), worker)
                    .whenComplete((unused, failure) -> {
                        if (failure == null) lateReplyAttempt.complete(null);
                        else lateReplyAttempt.completeExceptionally(failure);
                    });
            delivered.complete(message);
        });

        caller.submit(() -> {
            try (var scope = TraceContext.enter(TRACE)) {
                long started = System.nanoTime();
                Handler<EventBusMessage> callback = message -> {
                    callbacks.incrementAndGet();
                    firstReply.complete(new ObservedReply(message, TraceContext.current(),
                            caller.inEventLoop(), System.nanoTime() - started));
                };
                if (preferLocal) bus.request(TOPIC, "notebook", callback);
                else bus.request(new EventBusMessage("notebook").setTopic(TOPIC), false, false, callback);
            }
        }).get(5, SECONDS);

        var request = delivered.get(5, SECONDS);
        assertTrue(request.isLocal());
        assertEquals("notebook", request.getPayload().toString());
        var observed = firstReply.get(1, SECONDS);
        var timeout = observed.message();
        assertNotSame(request, timeout);
        assertTrue(timeout.failed());
        assertInstanceOf(CommTimeoutException.class, timeout.cause());
        assertEquals(TOPIC, timeout.getTopic());
        assertTrue(observed.elapsedNanos() >= MILLISECONDS.toNanos(TIMEOUT_MILLIS),
                "The timeout callback must not run before the configured deadline");
        assertEquals(TRACE, observed.trace());
        assertTrue(observed.onCallerContext());

        releaseReply.complete(null);
        lateReplyAttempt.get(5, SECONDS);
        // Drain before checking in case the late reply scheduled work back on the caller's loop.
        caller.submit(() -> {}).get(5, SECONDS);
        assertTrue(request.isTerminated());
        assertTrue(request.succeeded());
        assertEquals("late", request.getPayload().toString());
        assertEquals(1, callbacks.get());
        assertTrue(timeout.failed());
    }

    private record ObservedReply(EventBusMessage message, String trace, boolean onCallerContext, long elapsedNanos) {}

    @Test
    void rejectsAnOverdueFirstReplyEvenWhenTheTimeoutTaskCannotRunYet() throws Exception {
        start(false);
        var bus = app.eventBus();
        bus.getConfig().setTimeout(TIMEOUT_MILLIS);
        var caller = app.getContextEventLoopGroup().next();
        var worker = app.getWorkerEventLoopGroup().next();
        var delivered = new CompletableFuture<EventBusMessage>();
        var release = new CompletableFuture<Void>();
        var result = new CompletableFuture<EventBusMessage>();
        var callbacks = new AtomicInteger();
        bus.consumer(TOPIC, message -> {
            delivered.complete(message);
            // Hold the request's own event loop so the reply will precede timer execution.
            release.orTimeout(5, SECONDS).join();
            message.replySuccess("after deadline");
        });

        var dispatch = caller.submit(() -> bus.request(TOPIC, "request", response -> {
            callbacks.incrementAndGet();
            result.complete(response);
        }));
        try {
            var request = delivered.get(5, SECONDS);
            worker.schedule(() -> release.complete(null), TIMEOUT_MILLIS + 50, MILLISECONDS).get(5, SECONDS);
            dispatch.get(5, SECONDS);
            assertTrue(request.succeeded(), "The consumer made a real successful reply attempt");
            var timeout = result.get(1, SECONDS);
            assertTrue(timeout.failed());
            assertInstanceOf(CommTimeoutException.class, timeout.cause());
            caller.submit(() -> {}).get(5, SECONDS);
            assertEquals(1, callbacks.get());
        } finally {
            release.complete(null);
        }
    }

    @Test
    void preservesPreferredLocalSuccessAndExplicitRejection() throws Exception {
        verifyLocalReplies(true);
    }

    @Test
    void preservesSelectedLocalSuccessAndExplicitRejection() throws Exception {
        verifyLocalReplies(false);
    }

    private void verifyLocalReplies(boolean preferLocal) throws Exception {
        start(!preferLocal);
        var bus = app.eventBus();
        bus.getConfig().setTimeout(TIMEOUT_MILLIS);
        var rejection = new IllegalArgumentException("Quote rejected: discontinued SKU");
        bus.consumer("ready", message -> message.replySuccess("ok"));
        bus.consumer("rejected", message -> message.replyFail(rejection));

        var success = new EventBusMessage("notebook").setTopic("ready");
        var rejected = new EventBusMessage("notebook").setTopic("rejected");
        var observedSuccess = new CompletableFuture<EventBusMessage>();
        var observedRejection = new CompletableFuture<EventBusMessage>();
        var callbacks = new AtomicInteger();
        bus.request(success, false, preferLocal, response -> {
            callbacks.incrementAndGet();
            observedSuccess.complete(response);
        });
        bus.request(rejected, false, preferLocal, response -> {
            callbacks.incrementAndGet();
            observedRejection.complete(response);
        });

        assertSame(success, observedSuccess.getNow(null));
        assertTrue(success.succeeded());
        assertEquals("ok", success.getPayload().toString());
        assertSame(rejected, observedRejection.getNow(null));
        assertTrue(rejected.failed());
        assertEquals(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST_FAIL, rejected.getCode());
        assertSame(rejection, rejected.cause());
        app.getContextEventLoopGroup().next().schedule(() -> {}, TIMEOUT_MILLIS, MILLISECONDS).get(5, SECONDS);
        assertEquals(2, callbacks.get());
    }

    @Test
    void firstNonTerminalReplyDisarmsTimeoutAndKeepsTheReplyStream() throws Exception {
        start(false);
        var bus = app.eventBus();
        bus.getConfig().setTimeout(TIMEOUT_MILLIS);
        var caller = app.getContextEventLoopGroup().next();
        var received = new CompletableFuture<EventBusMessage>();
        var replies = new CopyOnWriteArrayList<String>();
        bus.consumer(TOPIC, message -> {
            message.reply(AsyncMessageStatus.SUCCEEDED, Buffer.buffer("partial"), null, false);
            received.complete(message);
        });

        caller.submit(() -> bus.request(TOPIC, "notebook", message ->
                replies.add(message.failed() ? "failed" : message.getPayload().toString()))).get(5, SECONDS);
        caller.schedule(() -> {}, TIMEOUT_MILLIS, MILLISECONDS).get(5, SECONDS);
        assertEquals(List.of("partial"), replies);
        received.get(5, SECONDS).replySuccess("final");
        assertEquals(List.of("partial", "final"), replies);
    }

    @Test
    void stoppingTheApplicationCancelsPendingLocalReplyWithContextStillRunning() throws Exception {
        start(false);
        var bus = app.eventBus();
        bus.getConfig().setTimeout(TIMEOUT_MILLIS);
        var caller = app.getContextEventLoopGroup().next();
        var received = new CompletableFuture<EventBusMessage>();
        var stopped = new CompletableFuture<Void>();
        var callbacks = new AtomicInteger();
        bus.consumer(TOPIC, received::complete);

        caller.submit(() -> {
            bus.request(TOPIC, "notebook", message -> callbacks.incrementAndGet());
            app.stopApplication(result -> {
                if (result.succeeded()) stopped.complete(null);
                else stopped.completeExceptionally(result.cause());
            });
        }).get(5, SECONDS);
        stopped.get(5, SECONDS);
        received.get(5, SECONDS).replySuccess("after stop");
        caller.schedule(() -> {}, TIMEOUT_MILLIS, MILLISECONDS).get(5, SECONDS);
        assertEquals(0, callbacks.get());
    }

    private void start(boolean clustered) throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        if (clustered) {
            config.setSecurityProfile(SecurityProfile.DEVELOPMENT);
        }
        app = new EventBusApplication("event-bus-local-request", config);
        if (clustered) {
            var loopback = SocketAddress.inetSocketAddress(0, "127.0.0.1");
            app.setClusterConfig(new ClusterConfig("local-request-test")
                    .setDiscoverySpiConfig(new DiscoveryConfig(loopback).setDiscoveryType(DiscoveryType.TCP))
                    .setCommunicationSpiConfig(new CommunicationSpiConfig(loopback)));
        }
        var ready = new CompletableFuture<Void>();
        app.deploy(result -> {
            if (result.succeeded()) ready.complete(null);
            else ready.completeExceptionally(result.cause());
        });
        ready.get(5, SECONDS);
        assertEquals(clustered, app.isClustered());
        if (!clustered) {
            assertTrue(app.tcpServerDiagnostics().sample(app.id(), null).listeners().isEmpty());
        }
    }

    @AfterEach
    void stop() throws Exception {
        if (app == null) return;
        try {
            stopApplication();
        } finally {
            app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
            app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
        }
    }

    private void stopApplication() throws Exception {
        var stopped = new CompletableFuture<Void>();
        app.stopApplication(result -> {
            if (result.succeeded()) stopped.complete(null);
            else stopped.completeExceptionally(result.cause());
        });
        stopped.get(5, SECONDS);
    }
}
