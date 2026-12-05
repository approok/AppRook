package com.approok.core.app;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.NodeHealth;
import com.approok.core.cluster.NodeResourceBuffer;
import com.approok.core.cluster.NodeResourceSample;
import com.approok.core.eventbus.EventBus;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;

import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.util.concurrent.ScheduledFuture;

class StandaloneApplicationShutdownTest {
    @Test
    void blockedHistoryDeliveryDoesNotStallTheContextDuringShutdown() throws Exception {
        var settings = AppRookConfig.defaultConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(1);
        settings.setTelemetryConfig(TelemetryConfig.of(new JsonObject("""
                {"schemaVersion":1,"nodeResources":{"jvmEnabled":true,"sampleIntervalMs":1000},
                 "resourceHistory":{"enabled":true}}
                """)));
        var app = new EventBusApplication("history-contention", settings);
        var originalWorker = app.getWorkerEventLoopGroup();
        var permitProbe = new AtomicBoolean();
        var worker = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory()) {
            @Override
            public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long initial, long delay, TimeUnit unit) {
                return super.scheduleWithFixedDelay(() -> {
                    if (permitProbe.get()) {
                        task.run();
                    }
                }, initial, delay, unit);
            }
        };
        app.setWorkerEventLoopGroup(worker);
        try {
            var ready = new CompletableFuture<AsyncResult<EventBusApplication>>();
            app.<EventBusApplication>deploy(ready::complete);
            assertTrue(ready.get(5, SECONDS).succeeded());
            // Hold the actual buffer monitor used by accept() and report(), as a contending reader would.
            var field = EventBus.class.getDeclaredField("resourceBuffer");
            field.setAccessible(true);
            var buffer = (NodeResourceBuffer) field.get(app.eventBus());
            long sequence;
            Thread waiting;
            synchronized (buffer) {
                sequence = buffer.report(app.id(), 0).lastSequence();
                long previousMeasurement = lastMeasurement(app);
                long started = System.currentTimeMillis();
                // Begin sampling with the buffer held, so the first delivery cannot race this setup.
                permitProbe.set(true);
                long timeout = System.nanoTime() + SECONDS.toNanos(5);
                while (lastMeasurement(app) <= previousMeasurement) {
                    assertTrue(System.nanoTime() < timeout, "Expected a fresh probe while the history reader holds the buffer");
                    Thread.sleep(10);
                }
                var late = new NodeResourceSample(started, new NodeResourceSample.Jvm(null, 1L, null, null), null);
                waiting = Thread.ofVirtual().start(() -> buffer.accept(late));
                var stopped = new CompletableFuture<AsyncResult<Void>>();
                var marker = new CompletableFuture<Void>();
                app.runOnContext(ignored -> app.stopApplication(stopped::complete));
                app.runOnContext(ignored -> marker.complete(null));
                marker.get(2, SECONDS);
                assertTrue(stopped.get(2, SECONDS).succeeded());
            }
            assertTrue(waiting.join(java.time.Duration.ofSeconds(5)));
            assertEquals(sequence, buffer.report(app.id(), 0).lastSequence());
        } finally {
            app.stopApplication(ignored -> {});
            app.getContextEventLoopGroup().shutdownGracefully(0, 5, SECONDS).sync();
            worker.shutdownGracefully(0, 5, SECONDS).sync();
            originalWorker.shutdownGracefully(0, 5, SECONDS).sync();
        }
    }

    private static long lastMeasurement(EventBusApplication app) throws Exception {
        var stamp = new CompletableFuture<Long>();
        app.eventBus().request(NodeHealth.topic(app.id()), new JsonObject(), reply -> {
            var payload = reply.getPayload();
            try {
                var resources = new JsonObject(payload).getJsonObject("resources");
                stamp.complete(resources == null ? 0L : resources.getLong("measuredAt"));
            } catch (RuntimeException error) {
                stamp.completeExceptionally(error);
            } finally {
                if (payload != null) payload.release();
            }
        });
        return stamp.get(5, SECONDS);
    }

    @Test
    void resourceTimersBelongToTheirDeploymentEvenAfterFailureAndRestart() throws Exception {
        var settings = AppRookConfig.defaultConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(1);
        settings.setTelemetryConfig(new TelemetryConfig(1, null, null, null, null,
                new TelemetryConfig.NodeResources(true, true, 1000)));
        var app = new EventBusApplication("resource-lifecycle", settings) {
            boolean failAfterBusStartup = true;
            @Override public void initEventBus(boolean clustered, Handler<AsyncResult<Void>> handler) {
                super.initEventBus(clustered, ready -> handler.handle(ready.succeeded() && failAfterBusStartup
                        ? Future.failedFuture("startup rejected") : ready));
            }
        };
        var original = app.getWorkerEventLoopGroup();
        var timers = new ArrayList<ScheduledFuture<?>>();
        var worker = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory()) {
            @Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long initial, long delay, TimeUnit unit) {
                var future = super.scheduleWithFixedDelay(task, initial, delay, unit);
                timers.add(future);
                return future;
            }
        };
        app.setWorkerEventLoopGroup(worker);
        try {
            var failed = new CompletableFuture<AsyncResult<EventBusApplication>>();
            app.<EventBusApplication>deploy(failed::complete);
            assertTrue(failed.get(5, SECONDS).failed());
            assertEquals(3, timers.size());
            assertTrue(timers.stream().allMatch(ScheduledFuture::isCancelled));

            app.failAfterBusStartup = false;
            for (int deployment = 1; deployment <= 2; deployment++) {
                timers.clear();
                var started = new CompletableFuture<AsyncResult<EventBusApplication>>();
                app.<EventBusApplication>deploy(started::complete);
                assertTrue(started.get(5, SECONDS).succeeded());
                assertEquals(3, timers.size());
                assertFalse(timers.stream().anyMatch(ScheduledFuture::isCancelled));

                var stopped = new CompletableFuture<AsyncResult<Void>>();
                app.stopApplication(stopped::complete);
                assertTrue(stopped.get(5, SECONDS).succeeded());
                assertTrue(timers.stream().allMatch(ScheduledFuture::isCancelled));
            }
        } finally {
            app.getContextEventLoopGroup().shutdownGracefully(0, 5, SECONDS).sync();
            worker.shutdownGracefully(0, 5, SECONDS).sync();
            original.shutdownGracefully(0, 5, SECONDS).sync();
        }
    }

    @Test
    void throwingShutdownCallbackIsInvokedOnce() throws Exception {
        var settings = AppRookConfig.defaultConfig();
        settings.setContextThreadCount(1);
        settings.setWorkerThreadCount(1);
        AppRookApplication app = new EventBusApplication("standalone-shutdown-test", settings);

        try {
            var ready = new CompletableFuture<AppRookApplication>();
            app.<AppRookApplication>deploy(result -> {
                if (result.succeeded()) {
                    ready.complete(result.result());
                } else {
                    ready.completeExceptionally(result.cause());
                }
            });
            assertSame(app, ready.get(5, SECONDS));

            var outcomes = new ArrayList<Boolean>();
            var callbackFailure = new IllegalStateException("test callback failure");
            var reported = assertThrows(IllegalStateException.class, () -> app.stopApplication(result -> {
                outcomes.add(result.succeeded());
                throw callbackFailure;
            }));
            assertSame(callbackFailure, reported);
            assertEquals(List.of(true), outcomes);
        } finally {
            var context = app.getContextEventLoopGroup().shutdownGracefully(0, 5, SECONDS);
            var workers = app.getWorkerEventLoopGroup().shutdownGracefully(0, 5, SECONDS);
            context.get(5, SECONDS);
            workers.get(5, SECONDS);
        }
    }
}
