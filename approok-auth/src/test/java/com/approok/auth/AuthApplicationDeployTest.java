package com.approok.auth;

import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.security.AuthOptions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuthApplicationDeployTest {
    @Test
    void deployReportsOriginalAuthInitializationFailure() throws Exception {
        var expected = new IllegalStateException("Auth initialization failed");
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var app = new AuthApplication("auth-deploy-test", config) {
            @Override
            @SuppressWarnings("unchecked")
            public <T extends WiApplication> WiApplication initEndPoint(Handler<AsyncResult<T>> handler) {
                handler.handle(Future.succeededFuture((T) this));
                return this;
            }

            @Override
            public AuthOptions getAuthOptions() {
                throw expected;
            }
        };
        app.setClusterConfig(new ClusterConfig("auth-deploy-test"));
        app.setClustered(false);

        var callbackCount = new AtomicInteger();
        var completion = new CompletableFuture<AsyncResult<AuthApplication>>();
        AsyncResult<AuthApplication> result;
        try {
            app.<AuthApplication>deploy(outcome -> {
                callbackCount.incrementAndGet();
                completion.complete(outcome);
            });
            result = completion.get(5, TimeUnit.SECONDS);
        } finally {
            var contextStopped = app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
            var workersStopped = app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS);
            contextStopped.get(5, TimeUnit.SECONDS);
            workersStopped.get(5, TimeUnit.SECONDS);
        }

        assertEquals(1, callbackCount.get());
        assertTrue(result.failed());
        assertSame(expected, result.cause());
    }
}
