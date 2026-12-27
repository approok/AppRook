package com.approok.core.app;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.telemetry.AppRookTelemetry;
import com.approok.core.telemetry.AppRookTelemetryConfig;
import com.approok.core.telemetry.AppRookTelemetryPool;
import com.approok.core.telemetry.WiTelemetry;
import com.approok.core.telemetry.WiTelemetryConfig;
import com.approok.core.threading.AppRookThread;

@SuppressWarnings("deprecation")
class AppRookRuntimeNamesTest {
    @Test
    void contextUsesAppRookThreadsWithTheExistingWorkerFlagsAndNames() throws Exception {
        var config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var context = new Context(config) {};
        try {
            checkWorker(context.getContextEventLoopGroup().submit(Thread::currentThread).get(5, SECONDS), "wilabs-context0");
            checkWorker(context.getWorkerEventLoopGroup().submit(Thread::currentThread).get(5, SECONDS), "wilabs-worker0");
        } finally {
            shutdown(context);
        }
    }

    private static void checkWorker(Thread thread, String name) {
        assertTrue(assertInstanceOf(AppRookThread.class, thread).isWorker());
        assertEquals(name, thread.getName());
        assertFalse(thread.isDaemon());
    }

    @Test
    void defaultProducerUsesTheNewSettingsWithoutChangingExplicitLegacySettings() {
        var config = AppRookConfig.defaultConfig();
        assertInstanceOf(AppRookTelemetryConfig.class, config.resolveTelemetryProducer());
        var explicit = new WiTelemetryConfig();
        config.setWiTelemetryConfig(explicit);
        assertSame(explicit, config.resolveTelemetryProducer());
    }

    @Test
    void bothNamesReachTheSamePoolWhenAnApplicationUsesLegacySettings() throws Exception {
        var producer = new WiTelemetryConfig();
        var config = WiLabsConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        config.setWiTelemetryConfig(producer);
        var app = new EventBusApplication("runtime-names", config);
        try {
            var started = new CompletableFuture<AsyncResult<EventBusApplication>>();
            app.<EventBusApplication>deploy(started::complete);
            assertSame(app, started.get(5, SECONDS).result());
            var pool = assertInstanceOf(AppRookTelemetryPool.class, AppRookTelemetry.get(app));
            assertSame(pool, WiTelemetry.get(app));
            assertSame(config, app.getWiLabsConfig());
            assertSame(producer, pool.getConfig());
        } finally {
            try {
                var stopped = new CompletableFuture<AsyncResult<Void>>();
                app.stopApplication(stopped::complete);
                assertTrue(stopped.get(5, SECONDS).succeeded());
            } finally {
                shutdown(app);
            }
        }
    }

    private static void shutdown(Context context) throws Exception {
        var eventLoop = context.getContextEventLoopGroup().shutdownGracefully(0, 5, SECONDS);
        var workers = context.getWorkerEventLoopGroup().shutdownGracefully(0, 5, SECONDS);
        eventLoop.get(5, SECONDS);
        workers.get(5, SECONDS);
    }
}
