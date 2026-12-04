package com.approok.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import org.junit.jupiter.api.Test;

class PrometheusMetricsDeploymentTest {
    @Test
    void completesTheApplicationWhenTheWorkerRejectsOptionalMetricsStartup() throws Exception {
        var runtime = runtime();
        var wrapper = new RecordingApplication();
        var initializer = new ApplicationInitializer(new String[0], wrapper);
        try {
            runtime.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(3, TimeUnit.SECONDS);

            initializer.completeDeployment(runtime, new JsonObject().put("port", 0));

            assertSame(runtime, wrapper.result.get(3, TimeUnit.SECONDS));
            assertEquals(1, wrapper.callbacks.get());
        } finally {
            runtime.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(3, TimeUnit.SECONDS);
        }
    }

    @Test
    void reportsOneFailureWhenTheContextRejectsDeploymentCompletion() throws Exception {
        var runtime = runtime();
        var wrapper = new RecordingApplication();
        var initializer = new ApplicationInitializer(new String[0], wrapper);
        try {
            runtime.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(3, TimeUnit.SECONDS);

            initializer.completeDeployment(runtime, new JsonObject().put("port", 0));

            var result = assertThrows(ExecutionException.class, () -> wrapper.result.get(3, TimeUnit.SECONDS));
            assertInstanceOf(RejectedExecutionException.class, result.getCause());
        } finally {
            runtime.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).get(3, TimeUnit.SECONDS);
        }
        assertEquals(1, wrapper.callbacks.get());
    }

    private static EventBusApplication runtime() {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return new EventBusApplication("metrics-deployment-test", config);
    }

    private static final class RecordingApplication extends AbstractApplication {
        private final CompletableFuture<WiApplication> result = new CompletableFuture<>();
        private final AtomicInteger callbacks = new AtomicInteger();

        @Override
        public void deployed(WiApplication application) {
            callbacks.incrementAndGet();
            result.complete(application);
        }

        @Override
        public void onBuildException(Throwable failure) {
            callbacks.incrementAndGet();
            result.completeExceptionally(failure);
        }

        @Override
        public void stop(Handler<AsyncResult<Void>> handler) {}
    }
}
