package com.approok.web.http.discoveryV2;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.cluster.ClusterConfig;
import com.approok.core.cluster.discovery.DiscoveryConfig;
import com.approok.core.eventbus.EventBusConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.security.AccessEntry;
import com.approok.core.socket.SocketAddress;
import com.approok.core.socket.spi.CommunicationSpiConfig;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.NodeType;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.sun.net.httpserver.HttpServer;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.channel.nio.NioEventLoopGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class HttpDiscoveryJoinStatusTest {
    private static final String HOST = "127.0.0.1";

    @TempDir Path storage;

    @Test void legacyPollingCanUseAnOverriddenStatusRequestWithoutHttpConfiguration() throws Exception {
        var members = new JsonArray().add(new JsonObject().put("id", "member"));
        var client = new HttpDiscoveryClientV2(null) {
            @Override public void requestJoinStatus(String token, Handler<AsyncResult<JsonObject>> handler) {
                assertEquals("legacy-token", token);
                handler.handle(Future.succeededFuture(new JsonObject().put("result", members)));
            }
        };

        var completed = new CompletableFuture<AsyncResult<JsonArray>>();
        client.waitForJoinResult("legacy-token", 1_000, 5_000, completed::complete);
        var result = completed.get(2, SECONDS);
        assertTrue(result.succeeded());
        assertEquals("member", result.result().getJsonObject(0).getString("id"));
    }

    @Test void theEventLoopRetryHonorsTheRemainingJoinDeadline() throws Exception {
        var group = new NioEventLoopGroup(1);
        try {
            var client = new HttpDiscoveryClientV2(null) {
                @Override public void requestJoinStatus(String token, Handler<AsyncResult<JsonObject>> handler) {
                    handler.handle(Future.succeededFuture(new JsonObject().put("status", "pending")));
                }
            };
            client.useClientGroup(group);

            var completed = new CompletableFuture<AsyncResult<JsonArray>>();
            client.waitForJoinResult("queued", 2_000, 150, completed::complete);
            var result = completed.get(1, SECONDS);
            assertTrue(result.failed());
            assertEquals("Join status timeout", result.cause().getMessage());
        } finally {
            group.shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
        }
    }

    @Test void aShortNegotiatedHoldPreservesTheStatusRequestInterval() throws Exception {
        var server = HttpServer.create(new InetSocketAddress(HOST, 0), 0);
        var requests = new AtomicInteger();
        var initialRequest = new AtomicLong();
        var nextRequest = new AtomicLong();
        var firstHold = new AtomicLong();
        server.createContext("/joinStatus", exchange -> {
            try (exchange) {
                var body = new JsonObject(new String(exchange.getRequestBody().readAllBytes(), UTF_8));
                boolean first = "queued".equals(body.getString("token")) && requests.incrementAndGet() == 1;
                if (first) {
                    initialRequest.set(System.nanoTime());
                    firstHold.set(body.getLong("waitMillis", 0L));
                    MILLISECONDS.sleep(firstHold.get());
                } else if ("queued".equals(body.getString("token"))) {
                    nextRequest.set(System.nanoTime());
                }
                String reply = first ? "{\"status\":\"pending\",\"waited\":true}" : "{\"result\":[]}";
                byte[] bytes = reply.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.getResponseHeaders().set("Connection", "close");
                exchange.sendResponseHeaders(first ? 202 : 200, bytes.length);
                exchange.getResponseBody().write(bytes);
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();

        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        var context = new Context(config) {};
        var group = new NioEventLoopGroup(1);
        try {
            var http = new HttpClientConfig();
            http.setResponseTimeout(600);
            var client = new HttpDiscoveryClientV2(context);
            client.setHttpClientConfig(http);
            client.setDiscoveryURL(URI.create("http://" + HOST + ":" + server.getAddress().getPort() + "/").toURL());
            client.useClientGroup(group);
            var probe = new CompletableFuture<AsyncResult<JsonObject>>();
            client.requestJoinStatus("warm", probe::complete);
            var warm = probe.get(4, SECONDS);
            assertTrue(warm.succeeded(), () -> String.valueOf(warm.cause()));

            var completed = new CompletableFuture<AsyncResult<JsonArray>>();
            client.waitForJoinResult("queued", 1_000, 5_000, 2_000, completed::complete);
            var result = completed.get(6, SECONDS);
            assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
            assertEquals(2, requests.get());
            assertEquals(500, firstHold.get());
            long gap = NANOSECONDS.toMillis(nextRequest.get() - initialRequest.get());
            assertTrue(gap >= 900, "Two status requests arrived " + gap + " ms apart");
        } finally {
            server.stop(0);
            group.shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
            context.getContextEventLoopGroup().shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
            context.getWorkerEventLoopGroup().shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
        }
    }

    @Test void aClosedWaiterReleasesItsSlotAndEachHoldHasABoundedLifetime() throws Exception {
        var runtime = AppRookConfig.defaultConfig();
        runtime.setCachePersistenceDirectory(storage.toString());
        runtime.setContextThreadCount(1);
        runtime.setWorkerThreadCount(1);

        var listener = new HttpDiscoveryServerConfig().setHost(HOST).setPort(freePort());
        listener.setWorkerThreads(1);
        var discovery = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP).setHttpDiscoveryServerConfig(listener);
        var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(0, HOST));
        communication.getServerConfig().setWorkerThreads(1);

        String cluster = "join-status-" + UUID.randomUUID();
        var app = new EventBusApplication("coordinator", runtime);
        app.setClusterConfig(new ClusterConfig(cluster).setCommunicationSpiConfig(communication)
                .setDiscoverySpiConfig(discovery));
        app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
        var deployed = new CompletableFuture<Void>();
        app.deploy(result -> {
            if (result.succeeded()) deployed.complete(null);
            else deployed.completeExceptionally(result.cause());
        });

        var first = new EmbeddedChannel();
        var next = new EmbeddedChannel();
        first.freezeTime();
        next.freezeTime();
        try {
            deployed.get(10, SECONDS);
            var server = (HttpDiscoveryV2) app.cluster().getDiscoverySpi();
            var active = server.enqueueJoinRequest(candidate(cluster));
            assertTrue(server.isJoinActive(active));
            var offer = server.acceptJoinRequest(candidate(cluster));
            var token = offer.getString("token");
            assertEquals(2_000L, offer.getLong(HttpDiscoveryV2.JOIN_STATUS_WAIT_MILLIS));
            assertFalse(offer.containsKey("members"));

            var discarded = new AtomicInteger();
            var replies = new ArrayList<JsonObject>();
            assertTrue(server.awaitJoinStatus(token, 2_000, first, replies::add, discarded::incrementAndGet));
            assertFalse(server.awaitJoinStatus(token, 2_000, next, replies::add, discarded::incrementAndGet));
            first.close().sync();
            first.runPendingTasks();
            assertEquals(1, discarded.get());
            assertTrue(replies.isEmpty());

            assertTrue(server.awaitJoinStatus(token, Long.MAX_VALUE, next, replies::add, discarded::incrementAndGet));
            next.advanceTimeBy(1_999, MILLISECONDS);
            next.runScheduledPendingTasks();
            assertTrue(replies.isEmpty());
            next.advanceTimeBy(1, MILLISECONDS);
            next.runScheduledPendingTasks();
            next.runPendingTasks();
            assertEquals(1, replies.size());
            assertEquals("pending", replies.getFirst().getString("status"));

            assertTrue(server.awaitJoinStatus(token, 10, next, replies::add, discarded::incrementAndGet));
            next.close().sync();
            next.runPendingTasks();
            next.advanceTimeBy(2_000, MILLISECONDS);
            next.runScheduledPendingTasks();
            assertEquals(2, discarded.get());
            assertEquals(1, replies.size());
        } finally {
            first.finishAndReleaseAll();
            next.finishAndReleaseAll();
            var stopped = new CompletableFuture<Void>();
            app.stopApplication(result -> {
                if (result.succeeded()) stopped.complete(null);
                else stopped.completeExceptionally(result.cause());
            });
            stopped.get(10, SECONDS);
        }
    }

    private static JsonObject candidate(String cluster) throws Exception {
        var id = UUID.randomUUID().toString();
        return new JsonObject().put("id", id).put("name", id).put("clusterName", cluster)
                .put("joinTime", System.nanoTime()).put("nodeType", NodeType.EventBusApp.value)
                .put("addresses", new JsonArray()).put("attributes", new JsonObject())
                .put("comAddress", new JsonObject().put("host", HOST).put("port", freePort()));
    }

    private static int freePort() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            return listener.getLocalPort();
        }
    }
}
