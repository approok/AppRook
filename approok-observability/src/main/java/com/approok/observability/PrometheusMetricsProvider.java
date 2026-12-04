package com.approok.observability;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.Context;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Serves node-local Prometheus metrics on a dedicated HTTP listener. */
public final class PrometheusMetricsProvider implements AutoCloseable {
    private static final String PATH = "/metrics";
    private static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    private static final int BACKLOG = 16;

    private final HttpServer server;
    private final ThreadPoolExecutor workers;
    private final AtomicBoolean closed = new AtomicBoolean();

    private PrometheusMetricsProvider(HttpServer server, ThreadPoolExecutor workers) {
        this.server = server;
        this.workers = workers;
    }

    /**
     * Starts the listener for a deployed context. The JSON accepts {@code host}, {@code port}, and
     * {@code eventBusTopics}. The last field is an exact topic allowlist. Call outside the event loop.
     * The provider also closes when the context's event loop group terminates.
     * @param context deployed AppRook runtime
     * @param settings listener configuration
     * @return the running provider
     * @throws IOException if the listener cannot bind
     */
    public static PrometheusMetricsProvider start(Context context, JsonObject settings) throws IOException {
        String host = settings.getString("host", "127.0.0.1");
        int port = settings.getInteger("port", 9464);
        if (host.isBlank()) throw new IllegalArgumentException("metricsConfig.host must not be blank");
        Set<String> topics = configuredTopics(settings);
        var server = HttpServer.create(new InetSocketAddress(host, port), BACKLOG);
        var workers = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(BACKLOG),
                Thread.ofPlatform().daemon().name("approok-prometheus").factory());
        var provider = new PrometheusMetricsProvider(server, workers);
        try {
            server.setExecutor(workers);
            server.createContext(PATH, exchange -> scrape(exchange, context, topics));
            server.start();
            context.getContextEventLoopGroup().terminationFuture().addListener(ignored -> provider.close());
            return provider;
        } catch (RuntimeException failure) {
            provider.close();
            throw failure;
        }
    }

    /** {@return the listener's actual bind address, including the port chosen for a zero port} */
    public InetSocketAddress address() {
        return server.getAddress();
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            server.stop(0);
            workers.shutdownNow();
        }
    }

    private static Set<String> configuredTopics(JsonObject settings) {
        if (!settings.containsKey("eventBusTopics")) return Set.of();
        JsonArray configured = settings.getJsonArray("eventBusTopics");
        if (configured == null) throw new IllegalArgumentException("metricsConfig.eventBusTopics must be an array");
        var topics = new LinkedHashSet<String>();
        for (Object entry : configured) {
            if (!(entry instanceof String topic) || topic.isBlank()) {
                throw new IllegalArgumentException("metricsConfig.eventBusTopics must contain nonblank strings");
            }
            topics.add(topic);
        }
        return Set.copyOf(topics);
    }

    private static void scrape(HttpExchange exchange, Context context, Set<String> topics) throws IOException {
        try (exchange) {
            if (!PATH.equals(exchange.getRequestURI().getRawPath())) {
                exchange.sendResponseHeaders(404, -1);
                return;
            }
            if (!"GET".equals(exchange.getRequestMethod())) {
                exchange.getResponseHeaders().set("Allow", "GET");
                exchange.sendResponseHeaders(405, -1);
                return;
            }
            byte[] body;
            try {
                body = PrometheusMetrics.sample(context, topics).getBytes(StandardCharsets.UTF_8);
            } catch (RuntimeException failure) {
                exchange.sendResponseHeaders(500, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", CONTENT_TYPE);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
        }
    }
}
