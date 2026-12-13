package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.telemetry.TraceContext;
import com.approok.provider.core.keyvalue.KeyValueConnectionOptions;
import com.approok.provider.core.keyvalue.KeyValueProvider;
import com.approok.provider.core.sql.types.ConnectionType;
import io.lettuce.core.RedisCommandTimeoutException;

/** Opt-in integration tests against dedicated Redis and Valkey servers forwarded to loopback. */
@Timeout(30)
class RedisValkeyIT {
    private static final String HOST = "127.0.0.1";
    private static final Duration TIMEOUT = Duration.ofSeconds(2);
    private static final Duration TTL = Duration.ofSeconds(20);
    private static final int MAX_PENDING_OPERATIONS = 256;

    private static Server[] servers() {
        String selected = System.getProperty("approok.it.keyvalue");
        if (selected == null) return Server.values();
        return new Server[] {Server.valueOf(selected.toUpperCase(Locale.ROOT))};
    }

    @ParameterizedTest
    @MethodSource("servers")
    void builderReadsReplacesAndExpiresUtf8Values(Server server) throws Exception {
        var provider = connect(server);
        try {
            String key = key();
            assertEquals(Optional.empty(), get(provider, key));
            RedisValkeyIT.<Void>success(handler -> provider.put(key, "İstanbul 🌙", TTL, handler));
            assertEquals(Optional.of("İstanbul 🌙"), get(provider, key));
            RedisValkeyIT.<Void>success(handler -> provider.put(key, "replacement", Duration.ofMillis(600), handler));
            assertEquals(Optional.of("replacement"), get(provider, key));

            awaitExpiry(provider, key);
            assertTrue(RedisValkeyIT.<Boolean>success(handler ->
                    provider.putIfAbsent(key, "new", Duration.ofMillis(600), handler)));
            assertFalse(RedisValkeyIT.<Boolean>success(handler -> provider.putIfAbsent(key, "ignored", TTL, handler)));
            assertEquals(Optional.of("new"), get(provider, key));
            awaitExpiry(provider, key);
        } finally {
            success(provider::close);
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void conditionalWriteHasOneWinnerAcrossTwoConnections(Server server) throws Exception {
        var first = connect(server);
        try {
            var second = connect(server);
            try {
                String key = key();
                var replies = new ArrayList<CompletableFuture<AsyncResult<Boolean>>>();
                for (int i = 0; i < 16; i++) {
                    var response = new CompletableFuture<AsyncResult<Boolean>>();
                    replies.add(response);
                    (i % 2 == 0 ? first : second).putIfAbsent(key, Integer.toString(i), TTL, response::complete);
                }
                var accepted = new ArrayList<String>();
                for (int i = 0; i < replies.size(); i++) {
                    var reply = replies.get(i).get(5, TimeUnit.SECONDS);
                    assertTrue(reply.succeeded(), () -> String.valueOf(reply.cause()));
                    if (reply.result()) accepted.add(Integer.toString(i));
                }
                assertEquals(1, accepted.size());
                assertEquals(Optional.of(accepted.getFirst()), get(second, key));
            } finally {
                success(second::close);
            }
        } finally {
            success(first::close);
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void reportsBadCredentialsWithoutPublishingAProvider(Server server) throws Exception {
        String wrong = "rejected-" + UUID.randomUUID();
        var settings = options(server.port(), wrong);
        var result = await(builder(server, settings)::build);
        assertTrue(result.failed(), "Authentication must be checked before build succeeds");
        assertFalse(settings.toString().contains(wrong));
        for (Throwable error = result.cause(); error != null; error = error.getCause()) {
            assertFalse(String.valueOf(error.getMessage()).contains(wrong), "Connection errors must not expose passwords");
        }
        var namedDefault = new KeyValueConnectionOptions(HOST, server.port(), "default", server.password(),
                false, TIMEOUT);
        KeyValueProvider recovered = success(builder(server, namedDefault)::build);
        try {
            assertEquals(Optional.empty(), get(recovered, key()));
        } finally {
            success(recovered::close);
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void reportsConnectionLossForAnOutstandingReadAndRejectsLaterCommands(Server server) throws Exception {
        String key = key();
        try (var relay = new ReplyGate(server.port())) {
            var provider = success(builder(server, options(relay.port(), server.password()))::build);
            try {
                RedisValkeyIT.<Void>success(handler -> provider.put(key, "stored", TTL, handler));
                relay.holdReplies = true;
                var pending = new CompletableFuture<AsyncResult<Optional<String>>>();
                var callbacks = new AtomicInteger();
                provider.get(key, result -> {
                    callbacks.incrementAndGet();
                    pending.complete(result);
                });
                assertTrue(relay.replyReceived.await(2, TimeUnit.SECONDS), "The read must reach the live server");
                relay.close();
                assertTrue(pending.get(5, TimeUnit.SECONDS).failed());
                assertTrue(RedisValkeyIT.<Optional<String>>await(handler -> provider.get(key, handler)).failed());
                assertEquals(1, callbacks.get());
            } finally {
                success(provider::close);
            }
        }
        var replacement = connect(server);
        try {
            assertEquals(Optional.of("stored"), get(replacement, key));
        } finally {
            success(replacement::close);
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void commandTimeoutFailsAndALaterReadCanStillComplete(Server server) throws Exception {
        try (var relay = new ReplyGate(server.port())) {
            var provider = success(builder(server, options(relay.port(), server.password()))::build);
            try {
                String key = key();
                RedisValkeyIT.<Void>success(handler -> provider.put(key, "stored", TTL, handler));
                relay.holdReplies = true;
                var outstanding = new CompletableFuture<AsyncResult<Optional<String>>>();
                provider.get(key, outstanding::complete);
                assertTrue(relay.replyReceived.await(2, TimeUnit.SECONDS), "The live reply must be held");
                var timeout = outstanding.get(5, TimeUnit.SECONDS);
                assertTrue(timeout.failed());
                assertInstanceOf(RedisCommandTimeoutException.class, timeout.cause());
                relay.holdReplies = false;
                relay.releaseReply.countDown();
                assertEquals(Optional.of("stored"), get(provider, key));
            } finally {
                success(provider::close);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void closeCompletesBothCallersAfterClosingTheTransport(Server server) throws Exception {
        try (var relay = new ReplyGate(server.port())) {
            var provider = success(builder(server, options(relay.port(), server.password()))::build);
            try {
                var first = new CompletableFuture<AsyncResult<Void>>();
                var second = new CompletableFuture<AsyncResult<Void>>();
                var callbacks = new AtomicInteger();
                provider.close(result -> { callbacks.incrementAndGet(); first.complete(result); });
                provider.close(result -> { callbacks.incrementAndGet(); second.complete(result); });
                var refused = RedisValkeyIT.<Optional<String>>await(handler -> provider.get(key(), handler));
                assertTrue(refused.failed());
                assertInstanceOf(IllegalStateException.class, refused.cause());
                assertTrue(first.get(5, TimeUnit.SECONDS).succeeded());
                assertTrue(second.get(5, TimeUnit.SECONDS).succeeded());
                assertTrue(relay.clientEof.await(2, TimeUnit.SECONDS), "Close must release the TCP connection");
                assertEquals(2, callbacks.get());
            } finally {
                success(provider::close);
            }
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void callbacksUseTheAppRookContextAndKeepTheCallersTrace(Server server) throws Exception {
        var context = new Context(contextConfig()) { };
        String trace = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        var builder = builder(server, options(server.port(), server.password())).setContext(context);
        try {
            var provider = success(builder::build);
            try {
                assertSame(context, provider.getContext());
                var checked = new CompletableFuture<Boolean>();
                try (var ignored = TraceContext.enter(trace)) {
                    provider.get(key(), reply -> checked.complete(reply.succeeded()
                            && context.getContextEventLoopGroup().next().inEventLoop()
                            && trace.equals(TraceContext.current())));
                }
                assertTrue(checked.get(5, TimeUnit.SECONDS));
                context.getContextEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
            } finally {
                success(provider::close);
            }
        } finally {
            stopContext(context);
        }
    }

    @ParameterizedTest
    @MethodSource("servers")
    void stalledContextBoundsPendingRepliesAndRecoversAfterDelivery(Server server) throws Exception {
        var blocked = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var posted = new CountDownLatch(MAX_PENDING_OPERATIONS);
        var countReplies = new AtomicBoolean();
        var context = new Context(contextConfig()) {
            @Override public void runOnContext(Handler<Void> action) {
                super.runOnContext(action);
                if (countReplies.get()) posted.countDown();
            }
        };
        try {
            var provider = success(builder(server, options(server.port(), server.password())).setContext(context)::build);
            try {
                String missing = key();
                String refusedKey = key();
                var pending = new ArrayList<CompletableFuture<AsyncResult<Optional<String>>>>();
                context.runOnContext(ignored -> {
                    blocked.countDown();
                    try {
                        release.await(8, TimeUnit.SECONDS);
                    } catch (InterruptedException error) {
                        Thread.currentThread().interrupt();
                    }
                });
                try {
                    assertTrue(blocked.await(2, TimeUnit.SECONDS));
                    countReplies.set(true);
                    for (int i = 0; i < MAX_PENDING_OPERATIONS; i++) {
                        var result = new CompletableFuture<AsyncResult<Optional<String>>>();
                        pending.add(result);
                        provider.get(missing, result::complete);
                    }
                    assertTrue(posted.await(5, TimeUnit.SECONDS), "All server replies must be queued on the stalled context");
                    assertTrue(pending.stream().noneMatch(CompletableFuture::isDone));
                    for (int i = 0; i < 16; i++) {
                        var rejected = new AtomicReference<AsyncResult<Boolean>>();
                        provider.putIfAbsent(refusedKey, "must not be written", TTL, rejected::set);
                        var reply = rejected.get();
                        assertTrue(reply != null && reply.failed(), "A full provider must reject inline");
                        assertInstanceOf(RejectedExecutionException.class, reply.cause());
                    }
                } finally {
                    release.countDown();
                }
                for (var result : pending) {
                    var reply = result.get(5, TimeUnit.SECONDS);
                    assertTrue(reply.succeeded());
                    assertEquals(Optional.empty(), reply.result());
                }
                assertEquals(Optional.empty(), get(provider, refusedKey));
                assertTrue(RedisValkeyIT.<Boolean>success(handler -> provider.putIfAbsent(
                        refusedKey, "written after callbacks drained", TTL, handler)));
            } finally {
                success(provider::close);
            }
        } finally {
            stopContext(context);
        }
    }

    private static AppRookConfig contextConfig() {
        var config = AppRookConfig.defaultConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return config;
    }

    private static void stopContext(Context context) throws Exception {
        context.getContextEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
        context.getWorkerEventLoopGroup().shutdownGracefully(0, 3, TimeUnit.SECONDS).get(5, TimeUnit.SECONDS);
    }

    @ParameterizedTest
    @MethodSource("servers")
    void invalidTtlFailsWithoutCreatingAKey(Server server) throws Exception {
        var provider = connect(server);
        try {
            String key = key();
            var invalid = RedisValkeyIT.<Void>await(handler -> provider.put(key, "invalid", Duration.ZERO, handler));
            assertTrue(invalid.failed());
            assertInstanceOf(IllegalArgumentException.class, invalid.cause());
            assertEquals(Optional.empty(), get(provider, key));
        } finally {
            success(provider::close);
        }
    }

    private static KeyValueProvider connect(Server server) throws Exception {
        return success(builder(server, options(server.port(), server.password()))::build);
    }

    private static Optional<String> get(KeyValueProvider provider, String key) throws Exception {
        return success(handler -> provider.get(key, handler));
    }

    private static void awaitExpiry(KeyValueProvider provider, String key) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
        while (get(provider, key).isPresent()) {
            assertTrue(System.nanoTime() < deadline, "The key must expire at the configured TTL");
            Thread.sleep(25);
        }
    }

    private static String key() {
        return "approok:it:" + UUID.randomUUID();
    }

    private static KeyValueProviderBuilder builder(Server server, KeyValueConnectionOptions options) {
        return DataSourceProviderBuilder.keyValueProvider().setConnectionType(server.type).setConnectionOptions(options);
    }

    private static KeyValueConnectionOptions options(int port, String password) {
        return new KeyValueConnectionOptions(HOST, port, null, password, false, TIMEOUT);
    }

    private static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var result = new CompletableFuture<AsyncResult<T>>();
        operation.accept(result::complete);
        return result.get(6, TimeUnit.SECONDS);
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var result = await(operation);
        if (result.failed()) throw new AssertionError("Key-value operation failed", result.cause());
        return result.result();
    }

    private enum Server {
        REDIS(ConnectionType.Redis), VALKEY(ConnectionType.Valkey);

        private final ConnectionType type;

        Server(ConnectionType type) {
            this.type = type;
        }

        int port() {
            return Integer.parseInt(setting("PORT"));
        }

        String password() {
            return setting("PASSWORD");
        }

        private String setting(String suffix) {
            String variable = "APPROOK_IT_" + name() + "_" + suffix;
            String value = System.getenv(variable);
            if (value == null) throw new IllegalStateException("Set " + variable + " for the dedicated live fixture");
            return value;
        }
    }

    /** Relays only loopback connections and can hold a genuine server reply until the test drops the socket. */
    private static final class ReplyGate implements AutoCloseable {
        private final ServerSocket listener = new ServerSocket(0, 1, InetAddress.getByName(HOST));
        private final ExecutorService tasks = Executors.newVirtualThreadPerTaskExecutor();
        private final CountDownLatch replyReceived = new CountDownLatch(1);
        private final CountDownLatch releaseReply = new CountDownLatch(1);
        private final CountDownLatch clientEof = new CountDownLatch(1);
        private volatile Socket client;
        private volatile Socket server;
        private volatile boolean holdReplies;

        ReplyGate(int upstreamPort) throws IOException {
            tasks.execute(() -> relay(upstreamPort));
        }

        int port() {
            return listener.getLocalPort();
        }

        private void relay(int upstreamPort) {
            try (Socket downstream = listener.accept(); Socket upstream = new Socket()) {
                client = downstream;
                server = upstream;
                upstream.connect(new InetSocketAddress(HOST, upstreamPort), 2000);
                tasks.execute(() -> forwardRequests(downstream, upstream));
                var input = upstream.getInputStream();
                var output = downstream.getOutputStream();
                byte[] data = new byte[4096];
                int size;
                while ((size = input.read(data)) >= 0) {
                    if (holdReplies) {
                        replyReceived.countDown();
                        if (!releaseReply.await(5, TimeUnit.SECONDS)) return;
                    }
                    output.write(data, 0, size);
                }
            } catch (IOException ignored) {
                // Closing the relay interrupts the two socket streams.
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private void forwardRequests(Socket downstream, Socket upstream) {
            try {
                downstream.getInputStream().transferTo(upstream.getOutputStream());
                clientEof.countDown();
                upstream.shutdownOutput();
            } catch (IOException ignored) {
                // Closing the relay interrupts the two socket streams.
            }
        }

        @Override
        public void close() throws Exception {
            listener.close();
            if (client != null) client.close();
            if (server != null) server.close();
            releaseReply.countDown();
            tasks.shutdown();
            assertTrue(tasks.awaitTermination(5, TimeUnit.SECONDS), "Test relay should stop");
        }
    }
}
