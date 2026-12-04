package com.approok.core.eventbus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractMessage;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.core.telemetry.TraceContext;
import org.junit.jupiter.api.Test;

class EventBusTracingTest {
    private static final String REQUEST = "00-4bf92f3577b34da6a3ce929d0e0e4736-cafebabecafebabe-01";
    private static final String CONSUMER = "00-4bf92f3577b34da6a3ce929d0e0e4736-0123456789abcdef-01";

    @Test
    void copiesTraceparentAcrossTheRemoteEnvelopeWithoutChangingThePayload() {
        var message = new EventBusMessage(new JsonObject().put("invoice", "demo")).setTopic("invoices.import");
        message.setTraceparent(REQUEST);
        var wire = message.serialize();
        try {
            var restored = (EventBusMessage) AbstractMessage.deserialize(wire);
            assertEquals(REQUEST, restored.getTraceparent());
            assertEquals("demo", restored.getBodyAsJsonObject().getString("invoice"));
            restored.setTraceparent("00-00000000000000000000000000000000-cafebabecafebabe-01");
            assertNull(restored.getTraceparent());
        } finally {
            wire.release();
        }
    }

    @Test
    void restoresRequestContextForRepliesAndClearsItFromReusedWorkerThreads() throws Exception {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var app = new EventBusApplication("event-bus-tracing-test", config);
        app.setClusterConfig(new ClusterConfig("local"));
        app.setClustered(false);
        var ready = new CompletableFuture<Void>();
        var parent = new CompletableFuture<String>();
        var ended = new CompletableFuture<Boolean>();
        try {
            app.tracer((kind, operation, traceparent) -> {
                assertEquals(RuntimeTracer.Kind.EVENT_BUS, kind);
                parent.complete(traceparent);
                return new RuntimeTracer.Span() {
                    @Override public String traceparent() { return CONSUMER; }
                    @Override public void end(boolean failed) { ended.complete(failed); }
                };
            });
            app.deploy(result -> {
                if (result.succeeded()) ready.complete(null);
                else ready.completeExceptionally(result.cause());
            });
            ready.get(5, TimeUnit.SECONDS);
            var observedConsumer = new CompletableFuture<String>();
            app.eventBus().consumer("invoices.import", message -> app.runOnWorker(ignored -> {
                observedConsumer.complete(TraceContext.current());
                message.replySuccess("ok");
            }));
            var observedReply = new CompletableFuture<String>();
            var reply = new CompletableFuture<Boolean>();
            try (var scope = TraceContext.enter(REQUEST)) {
                app.eventBus().request("invoices.import", "invoice", message -> {
                    observedReply.complete(TraceContext.current());
                    reply.complete(message.succeeded());
                });
                assertEquals(REQUEST, TraceContext.current());
            }
            assertNull(TraceContext.current());
            assertTrue(reply.get(5, TimeUnit.SECONDS));
            assertEquals(REQUEST, parent.get(5, TimeUnit.SECONDS));
            assertEquals(CONSUMER, observedConsumer.get(5, TimeUnit.SECONDS));
            assertEquals(REQUEST, observedReply.get(5, TimeUnit.SECONDS));
            assertEquals(false, ended.get(5, TimeUnit.SECONDS));
            var next = new CompletableFuture<String>();
            app.runOnWorker(ignored -> next.complete(TraceContext.current()));
            assertNull(next.get(5, TimeUnit.SECONDS));
        } finally {
            app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }
}
