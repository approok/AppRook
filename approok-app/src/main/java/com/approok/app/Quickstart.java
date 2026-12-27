package com.approok.app;

import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.web.HttpUtil;
import com.approok.web.config.HttpServerConfig;
import com.approok.web.http.HttpServer;
import com.approok.web.http.route.HttpRouter;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.function.Consumer;

import static java.util.concurrent.TimeUnit.SECONDS;

/** Starts a local HTTP endpoint from the AppRook App package. */
public final class Quickstart {
    private static final String LOOPBACK = "127.0.0.1";
    private static final int TIMEOUT_SECONDS = 5;
    private static final byte[] BODY = "AppRook is running\n".getBytes(StandardCharsets.UTF_8);

    private final CountDownLatch stopped = new CountDownLatch(1);
    private EventBusApplication application;
    private HttpServer server;

    private Quickstart() {
    }

    /**
     * Prints the loopback URL after the local listener binds and serves requests until shutdown.
     *
     * @param args unused
     * @throws Exception if startup fails
     */
    public static void main(String[] args) throws Exception {
        var quickstart = new Quickstart();
        Runtime.getRuntime().addShutdownHook(new Thread(quickstart::shutdown, "approok-quickstart-shutdown"));
        try {
            quickstart.start();
            quickstart.stopped.await();
        } catch (Exception | Error failure) {
            try {
                quickstart.stop();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private synchronized void start() throws Exception {
        if (stopped.getCount() == 0) return;

        var runtime = AppRookConfig.defaultConfig();
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);
        application = new EventBusApplication("quickstart", runtime);
        application.setAttributes(new HashMap<>());
        Quickstart.<AppRookApplication>await(application::deploy);

        var config = new HttpServerConfig().setHost(LOOPBACK).setPort(0).setRootPath("/");
        config.setWorkerThreads(1);
        var router = new HttpRouter(application);
        router.route(HttpMethod.GET, "/").handler(request -> HttpUtil.endResponse(
                request.response(), HttpResponseStatus.OK, "text/plain; charset=utf-8", BODY));
        server = new HttpServer(application, config).requestHandler(router);
        await(server::listen);

        System.out.println("http://" + LOOPBACK + ":" + config.getPort() + "/");
    }

    private void shutdown() {
        try {
            stop();
        } catch (Exception failure) {
            failure.printStackTrace(System.err);
        }
    }

    private synchronized void stop() throws Exception {
        if (stopped.getCount() == 0) return;

        try {
            if (server != null) {
                try {
                    Quickstart.<Void>await(server.stopGracefully()::onComplete);
                } finally {
                    server.getEventLoopGroup().shutdownGracefully(0, TIMEOUT_SECONDS, SECONDS)
                            .get(TIMEOUT_SECONDS, SECONDS);
                }
            }
        } finally {
            try {
                if (application != null) {
                    try {
                        Quickstart.<Void>await(application::stopApplication);
                    } finally {
                        var context = application.getContextEventLoopGroup().shutdownGracefully(0, TIMEOUT_SECONDS, SECONDS);
                        var workers = application.getWorkerEventLoopGroup().shutdownGracefully(0, TIMEOUT_SECONDS, SECONDS);
                        context.get(TIMEOUT_SECONDS, SECONDS);
                        workers.get(TIMEOUT_SECONDS, SECONDS);
                    }
                }
            } finally {
                stopped.countDown();
            }
        }
    }

    private static <T> void await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var finished = new CompletableFuture<T>();
        operation.accept(result -> {
            if (result.succeeded()) {
                finished.complete(result.result());
            } else {
                finished.completeExceptionally(result.cause());
            }
        });
        finished.get(TIMEOUT_SECONDS, SECONDS);
    }
}
