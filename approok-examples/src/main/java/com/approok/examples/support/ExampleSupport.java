package com.approok.examples.support;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiApplication;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.json.JsonObject;

/** Houses the startup, waiting and cleanup code shared by the runnable lessons. */
public final class ExampleSupport {

    private static final int TIMEOUT_SECONDS = 10;

    private ExampleSupport() {
    }

    /** {@return a small runtime with one context thread and one worker thread} */
    public static AppRookConfig appRookConfig() {
        AppRookConfig config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return config;
    }

    /**
     * Returns a small runtime with one context thread and one worker thread.
     *
     * @return runtime configuration
     * @deprecated use {@link #appRookConfig()}
     */
    @Deprecated
    public static WiLabsConfig runtimeConfig() {
        return appRookConfig();
    }

    /**
     * Loads a bundled JSON settings file. Pass {@code -c --f <path>} to use a local file.
     *
     * @param resource absolute classpath resource used when no arguments are supplied
     * @param args the application's command-line arguments
     * @return parsed settings
     * @throws IOException if the selected file cannot be read
     */
    public static JsonObject readConfig(String resource, String[] args) throws IOException {
        if (args.length == 3 && "-c".equals(args[0]) && "--f".equals(args[1])) {
            return new JsonObject(Files.readString(Path.of(args[2])));
        }
        if (args.length != 0) {
            throw new IllegalArgumentException("Use no arguments or -c --f <path-to-config.json>");
        }
        try (var input = ExampleSupport.class.getResourceAsStream(resource)) {
            if (input == null) {
                throw new IOException("Missing bundled configuration " + resource);
            }
            return new JsonObject(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    /**
     * Bridges an AppRook callback to a bounded wait on the launcher thread.
     *
     * @param <T> result type
     * @param start operation that reports its result to the supplied callback
     * @return successful result
     * @throws Exception if the operation fails, times out or the wait is interrupted
     */
    public static <T> T await(Consumer<Handler<AsyncResult<T>>> start) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        start.accept(completed -> {
            if (completed.succeeded()) {
                result.complete(completed.result());
            } else {
                result.completeExceptionally(completed.cause());
            }
        });
        return result.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Waits for an AppRook future on the launcher thread.
     *
     * @param <T> result type
     * @param future running operation
     * @return successful result
     * @throws Exception if the operation fails, times out or the wait is interrupted
     */
    public static <T> T await(Future<T> future) throws Exception {
        return await(future::onComplete);
    }

    /**
     * Supplies the name used by the current startup banner for standalone applications.
     *
     * @param app runtime about to be deployed
     */
    public static void prepareStandalone(WiApplication app) {
        if (!app.isClustered() && app.getClusterConfig() == null) {
            app.setClusterConfig(new ClusterConfig("local"));
            app.setClustered(false);
        }
    }

    /**
     * Starts an example runtime and waits until its application services are ready.
     *
     * @param app application to deploy
     * @throws Exception if deployment fails or the wait is interrupted or times out
     */
    public static void deploy(WiApplication app) throws Exception {
        prepareStandalone(app);
        ExampleSupport.<WiApplication>await(app::deploy);
    }

    /**
     * Stops and joins the runtime's context and worker event loops. Call after closing any
     * application-owned services, on a launcher thread outside of both event loops.
     *
     * @param context runtime that owns the event loops
     * @throws Exception if shutdown fails or the wait is interrupted or times out
     */
    public static void shutdown(Context context) throws Exception {
        var eventLoop = context.getContextEventLoopGroup().shutdownGracefully(0, TIMEOUT_SECONDS, TimeUnit.SECONDS);
        var workerLoop = context.getWorkerEventLoopGroup().shutdownGracefully(0, TIMEOUT_SECONDS, TimeUnit.SECONDS);
        eventLoop.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
        workerLoop.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }
}
