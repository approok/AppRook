package com.approok.mqtt.broker;

import java.net.InetSocketAddress;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.WiApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.WiLabsConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.eventbus.EventBus.ConsumerRegistration;
import com.approok.core.type.NodeType;
import io.netty.channel.EventLoopGroup;

/**
 * Deploys a single embedded MQTT broker and owns its runtime pools. Supply listener settings
 * before deployment and read {@link #listenerAddresses()} after startup to see the actual bound
 * ports.
 */
public final class MqttBrokerApplication extends EventBusApplication {
    private final transient EventLoopGroup ownedContext = getContextEventLoopGroup();
    private final transient EventLoopGroup ownedWorker = getWorkerEventLoopGroup();
    /**
     * The settings used when the broker starts.
     */
    private MqttBrokerConfig config = MqttBrokerConfig.defaults();
    private transient CompletableFuture<Void> startup;
    private transient CompletableFuture<Void> shutdown;
    private transient volatile MqttBrokerServer server;
    private transient ConsumerRegistration inspection;
    /**
     * Whether shutdown has started.
     */
    private volatile boolean closing;

    /**
     * Creates the runtime for a broker that has yet to start.
     *
     * @param name the name of the resource
     * @param runtime the runtime that owns this component
     */
    public MqttBrokerApplication(String name, AppRookConfig runtime) {
        this(name, AppRookConfig.toLegacy(runtime));
    }

    /**
     * Creates the application with legacy runtime settings.
     *
     * @param name application name
     * @param runtime runtime settings
     * @deprecated use {@link #MqttBrokerApplication(String, AppRookConfig)}
     */
    @Deprecated
    public MqttBrokerApplication(String name, WiLabsConfig runtime) {
        super(name, runtime);
    }

    /**
     * Replaces the settings used on startup.
     *
     * @param config the configuration to apply
     * @throws IllegalStateException if the broker lifecycle has begun
     */
    public synchronized void setMqttBrokerConfig(MqttBrokerConfig config) {
        if (startup != null || closing) throw new IllegalStateException("Broker lifecycle has started");
        this.config = Objects.requireNonNull(config);
    }

    /**
     * {@return the current broker settings}
     */
    public MqttBrokerConfig getMqttBrokerConfig() { return config; }

    @Override public NodeType nodeType() { return NodeType.MqttBrokerApp; }

    @Override public void initAttributes(Map<String, Object> attributes) {
        super.initAttributes(attributes);
        attributes.put("hasMqttEndPoint", true);
    }

    /**
     * {@return whether a broker listener is active and shutdown has not begun}
     */
    public boolean isAcceptingMqttTraffic() {
        var current = server;
        return !closing && current != null && current.isListening();
    }

    /**
     * Actual bound endpoints, including OS-assigned ports, once startup succeeds.
     *
     * @return the bound addresses of the active MQTT listeners
     */
    public List<InetSocketAddress> listenerAddresses() {
        var current = server;
        return current == null ? List.of() : current.addresses();
    }

    /**
     * QoS 0 publications dropped at admission because their recipient work exceeded the pending
     * limits.
     *
     * @return the number of publications dropped when fan-out could not be queued
     */
    public long droppedFanoutPublications() {
        var current = server;
        return current == null ? 0 : current.droppedFanoutPublications();
    }

    @Override @SuppressWarnings("unchecked")
    public <T extends WiApplication> void deploy(Handler<AsyncResult<T>> handler) {
        startOnce().whenComplete((unused, error) -> handler.handle(error == null
                ? Future.succeededFuture((T) this) : Future.failedFuture(cause(error))));
    }

    private synchronized CompletableFuture<Void> startOnce() {
        if (closing) return CompletableFuture.failedFuture(new IllegalStateException("Broker is stopping or stopped"));
        if (startup == null) startup = CompletableFuture.runAsync(this::start, Thread::startVirtualThread);
        return startup;
    }

    private void start() {
        try {
            var runtime = new CompletableFuture<AppRookApplication>();
            super.<AppRookApplication>deploy(result -> complete(runtime, result));
            runtime.join();
            var broker = new MqttBrokerServer(config, getContextEventLoopGroup().next());
            server = broker;
            broker.start(() -> closing);
            inspection = eventBus().registerMqttBrokerInspection(request -> broker.inspect(id(), request));
        } catch (Exception failure) {
            try { closeResources(); } catch (RuntimeException cleanup) { failure.addSuppressed(cleanup); }
            throw new CompletionException(failure);
        }
    }

    @Override public void stopApplication(Handler<AsyncResult<Void>> handler) {
        var cleanup = stopOnce();
        var timeout = config.store().stopTimeoutMillis();
        // Only the observer times out. Cleanup still owns the channels, database and directory lock.
        BiConsumer<Void, Throwable> notify = (unused, error) -> handler.handle(error == null
                ? Future.succeededFuture() : Future.failedFuture(cause(error)));
        if (timeout == null) cleanup.whenComplete(notify);
        else cleanup.copy().orTimeout(timeout, TimeUnit.MILLISECONDS).whenCompleteAsync(notify, Thread::startVirtualThread);
    }

    private synchronized CompletableFuture<Void> stopOnce() {
        closing = true;
        if (shutdown == null) {
            var current = server;
            if (current != null) current.stopAdmission();
            var starting = startup == null ? CompletableFuture.<Void>completedFuture(null) : startup;
            shutdown = starting.handleAsync((unused, error) -> {
                // Failed startup has already rolled back its listeners and runtime.
                if (error == null) closeResources();
                return null;
            }, Thread::startVirtualThread);
        }
        return shutdown;
    }

    private void closeResources() {
        try {
            try {
                if (inspection != null) inspection.close();
                if (server != null) server.close();
            } finally {
                server = null;
                var stopped = new CompletableFuture<Void>();
                super.stopApplication(result -> complete(stopped, result));
                stopped.join();
            }
        } finally {
            var contextStop = ownedContext.shutdownGracefully(0, 5, TimeUnit.SECONDS);
            var workerStop = ownedWorker.shutdownGracefully(0, 5, TimeUnit.SECONDS);
            contextStop.syncUninterruptibly();
            workerStop.syncUninterruptibly();
        }
    }

    private static <T> void complete(CompletableFuture<T> future, AsyncResult<T> result) {
        if (result.succeeded()) future.complete(result.result());
        else future.completeExceptionally(result.cause());
    }

    private static Throwable cause(Throwable error) {
        while (error instanceof CompletionException && error.getCause() != null) error = error.getCause();
        return error;
    }
}
