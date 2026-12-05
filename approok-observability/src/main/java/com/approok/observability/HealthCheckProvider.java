package com.approok.observability;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;

import com.approok.core.app.WiApplication;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Serves bounded liveness and readiness checks on an application-owned HTTP listener. */
public final class HealthCheckProvider implements AutoCloseable {
    private static final String LIVE_PATH = "/livez";
    private static final String READY_PATH = "/readyz";
    private static final int BACKLOG = 16;
    private static final byte[] UP = "{\"status\":\"UP\"}\n".getBytes(StandardCharsets.UTF_8);
    private static final byte[] DOWN = "{\"status\":\"DOWN\"}\n".getBytes(StandardCharsets.UTF_8);

    private final WiApplication runtime;
    private final HttpServer server;
    private final ExecutorService workers;
    private final Semaphore probeSlots = new Semaphore(BACKLOG + 1);
    private final BooleanSupplier endpointReady;
    private final ReentrantLock endpointCheckLock = new ReentrantLock();
    private final Set<String> requiredTopics;
    private final int timeoutMs;
    private final AtomicBoolean closing = new AtomicBoolean();
    private volatile boolean deployed;
    private CompletableFuture<Void> heartbeat;

    private HealthCheckProvider(WiApplication runtime, HttpServer server, ExecutorService workers,
            BooleanSupplier endpointReady, Set<String> requiredTopics, int timeoutMs) {
        this.runtime = runtime;
        this.server = server;
        this.workers = workers;
        this.endpointReady = endpointReady;
        this.requiredTopics = requiredTopics;
        this.timeoutMs = timeoutMs;
    }

    /**
     * Binds the probe listener. Mark the application ready after its deployment hook succeeds.
     *
     * @param runtime the runtime that owns this component
     * @param settings the settings used to produce this report
     * @param endpointReady the check for whether the endpoint is ready
     * @return the health check provider installed on this runtime
     * @throws java.io.IOException if the health listener cannot bind
     */
    public static HealthCheckProvider start(WiApplication runtime, JsonObject settings, BooleanSupplier endpointReady)
            throws IOException {
        String host = settings.getString("host", "127.0.0.1");
        int port = settings.getInteger("port", 9465);
        int timeoutMs = settings.getInteger("timeoutMs", 250);
        if (host.isBlank()) throw new IllegalArgumentException("healthConfig.host must not be blank");
        if (timeoutMs < 1 || timeoutMs > 10_000) throw new IllegalArgumentException("healthConfig.timeoutMs must be between 1 and 10000");
        Set<String> topics = configuredTopics(settings);
        var server = HttpServer.create(new InetSocketAddress(host, port), BACKLOG);
        var workers = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("approok-health-", 0).factory());
        var provider = new HealthCheckProvider(runtime, server, workers, endpointReady, topics, timeoutMs);
        try {
            server.setExecutor(provider::executeProbe);
            server.createContext(LIVE_PATH, exchange -> provider.probe(exchange, LIVE_PATH));
            server.createContext(READY_PATH, exchange -> provider.probe(exchange, READY_PATH));
            server.start();
            runtime.onStopping(provider::closeAsync);
            runtime.getContextEventLoopGroup().terminationFuture().addListener(ignored -> provider.closeAsync());
            return provider;
        } catch (RuntimeException failure) {
            provider.close();
            throw failure;
        }
    }

    /** {@return the address bound by the probe listener} */
    public InetSocketAddress address() {
        return server.getAddress();
    }

    /** Enables readiness checks after successful deployment. */
    public void deployed() {
        deployed = true;
    }

    @Override
    public void close() {
        if (closing.compareAndSet(false, true)) stopListener();
    }

    private void closeAsync() {
        if (closing.compareAndSet(false, true)) Thread.startVirtualThread(this::stopListener);
    }

    private void stopListener() {
        try {
            server.stop(0);
        } finally {
            workers.shutdownNow();
        }
    }

    private void executeProbe(Runnable request) {
        // Keep the previous limit of one active probe plus the pending queue capacity.
        if (!probeSlots.tryAcquire()) throw new RejectedExecutionException("Health probe capacity reached");
        try {
            workers.execute(() -> {
                try {
                    request.run();
                } finally {
                    probeSlots.release();
                }
            });
        } catch (RuntimeException | Error failure) {
            probeSlots.release();
            throw failure;
        }
    }

    private void probe(HttpExchange exchange, String path) throws IOException {
        try (exchange) {
            if (!path.equals(exchange.getRequestURI().getRawPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            boolean up = path.equals(LIVE_PATH) ? responsive() : ready();
            byte[] body = up ? UP : DOWN;
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(up ? 200 : 503, body.length);
            exchange.getResponseBody().write(body);
        }
    }

    private boolean responsive() {
        if (runtime.getContextEventLoopGroup().isShuttingDown()) return false;
        try {
            pendingHeartbeat().get(timeoutMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (RejectedExecutionException | ExecutionException | TimeoutException unavailable) {
            return false;
        }
    }

    private synchronized CompletableFuture<Void> pendingHeartbeat() {
        if (heartbeat == null || heartbeat.isDone()) {
            var pending = new CompletableFuture<Void>();
            runtime.runOnContext(ignored -> pending.complete(null));
            heartbeat = pending;
        }
        return heartbeat;
    }

    private boolean ready() {
        if (!deployed || closing.get() || !responsive() || !checkEndpoint()) return false;
        if (requiredTopics.isEmpty()) return true;
        var eventBus = runtime.eventBus();
        return eventBus != null && requiredTopics.stream().allMatch(eventBus.getLocalConsumers()::containTopic);
    }

    private boolean checkEndpoint() {
        // Keep supplied readiness callbacks serialized without serializing context waits or liveness.
        try {
            endpointCheckLock.lockInterruptibly();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
        try {
            return !closing.get() && endpointReady.getAsBoolean();
        } finally {
            endpointCheckLock.unlock();
        }
    }

    private static Set<String> configuredTopics(JsonObject settings) {
        if (!settings.containsKey("requiredEventBusTopics")) return Set.of();
        JsonArray configured = settings.getJsonArray("requiredEventBusTopics");
        if (configured == null) throw new IllegalArgumentException("healthConfig.requiredEventBusTopics must be an array");
        var topics = new HashSet<String>();
        for (Object entry : configured) {
            if (!(entry instanceof String topic) || topic.isBlank()) {
                throw new IllegalArgumentException("healthConfig.requiredEventBusTopics must contain nonblank strings");
            }
            topics.add(topic);
        }
        return Set.copyOf(topics);
    }
}
