package com.approok.web.http.discoveryV2;

import com.approok.core.Context;
import com.approok.core.app.SecurityProfile;
import com.approok.core.documentation.DiscoveryDocumentationConfig;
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
import com.approok.core.socket.tcp.TCPServer;
import com.approok.core.tls.JksConfig;
import com.approok.core.tls.KeyStoreConfig;
import com.approok.core.tls.KeyStoreHelper;
import com.approok.core.type.DiscoveryType;
import com.approok.core.type.NodeType;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.config.HttpDiscoveryServerConfig;
import com.approok.web.http.HttpRequest;
import com.approok.web.http.HttpServer;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoopGroup;
import io.netty.handler.codec.http.HttpResponse;
import io.netty.util.ReferenceCountUtil;
import io.netty.channel.nio.NioEventLoopGroup;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.SocketException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.NANOSECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.*;

class HttpDiscoveryJoinStatusTest {
    private static final String HOST = "127.0.0.1";
    private static final String ROOT = "/dsc";
    private static final String CAPABILITY = "joinStatusWaitMillis";
    private static final String WAIT = "waitMillis";
    private static final String TOKEN = "fixture-status-token";
    private static final String PENDING = "{\"status\":\"pending\"}";
    private static final String RESULT = "{\"status\":\"done\",\"result\":[]}";
    private static final int TIMING_TOLERANCE_MS = 250;
    private static final io.netty.util.AttributeKey<Boolean> OBSERVATION_INSTALLED =
            io.netty.util.AttributeKey.valueOf(HttpDiscoveryJoinStatusTest.class, "statusFixtureObservation");

    @TempDir Path storage;

    @Test void oversizedStatusFailsAtTheHeaderWithoutWaitingForTheBody() throws Exception {
        try (var peer = new StatusPeer(5_000)) {
            peer.config.setMaxInboundFrameBytes(16);
            var result = new CompletableFuture<AsyncResult<JsonObject>>();
            peer.client.requestJoinStatus(TOKEN, result::complete);
            try (var request = peer.takeStatus()) {
                request.wire.write(StatusRequest.responseHead(200, RESULT));
                assertTrue(result.get(2, SECONDS).failed());
            }
        }
    }

    @Test void onlyExplicitStatusOverloadCanRetryWithinTheOriginalDeadline() throws Exception {
        try (var peer = new StatusPeer(1_500)) {
            var result = new CompletableFuture<AsyncResult<JsonArray>>();
            peer.client.waitForJoinResult(TOKEN, 20, 2_000, result::complete);
            try (var request = peer.takeStatus()) { request.reply(503, "{\"cause\":\"OVERLOADED\"}"); }
            assertTrue(result.get(1, SECONDS).failed(), "No automatic retry by default");

            peer.client.statusOverloadRetries(1);
            var retried = new CompletableFuture<AsyncResult<JsonArray>>();
            peer.client.waitForJoinResult(TOKEN, 20, 2_000, retried::complete);
            try (var request = peer.takeStatus()) { request.reply(503, "{\"cause\":\"OVERLOADED\"}"); }
            try (var request = peer.takeStatus()) { request.reply(200, RESULT); }
            assertTrue(retried.get(1, SECONDS).succeeded());

            var exhausted = new CompletableFuture<AsyncResult<JsonArray>>();
            peer.client.waitForJoinResult(TOKEN, 20, 2_000, exhausted::complete);
            for (int i = 0; i < 2; i++) {
                try (var request = peer.takeStatus()) { request.reply(503, "{\"cause\":\"OVERLOADED\"}"); }
            }
            assertEquals("OVERLOADED", exhausted.get(1, SECONDS).cause().getMessage());

            var shortBudget = new CompletableFuture<AsyncResult<JsonArray>>();
            peer.client.waitForJoinResult(TOKEN, 2_000, 1_000, shortBudget::complete);
            try (var request = peer.takeStatus()) { request.reply(503, "{\"cause\":\"OVERLOADED\"}"); }
            assertEquals("OVERLOADED", shortBudget.get(1, SECONDS).cause().getMessage());

            var denied = new CompletableFuture<AsyncResult<JsonArray>>();
            peer.client.waitForJoinResult(TOKEN, 20, 2_000, denied::complete);
            try (var request = peer.takeStatus()) { request.reply(403, "{\"cause\":\"OVERLOADED\"}"); }
            assertTrue(denied.get(1, SECONDS).failed());
        }
    }

    @Test void retryWindowsGrowWithoutOverlapOrUnlimitedCounts() {
        var config = new com.approok.core.cluster.discovery.DiscoveryConfig();
        assertEquals(0, config.getJoinStatusOverloadRetries());
        assertThrows(IllegalArgumentException.class, () -> config.setJoinStatusOverloadRetries(-1));
        assertThrows(IllegalArgumentException.class, () -> config.setJoinStatusOverloadRetries(4));
        for (int attempt = 0; attempt < 3; attempt++) {
            long lower = 100L << attempt;
            long delay = HttpDiscoveryClientV2.overloadDelayMillis(100, attempt);
            assertTrue(delay >= lower && delay < 2 * lower);
        }
    }

    @Test void legacyOverrideStillWorksWithoutHttpConfiguration() throws Exception {
        var client = new HttpDiscoveryClientV2(null) {
            @Override public void requestJoinStatus(String token, Handler<AsyncResult<JsonObject>> handler) {
                assertEquals(TOKEN, token);
                handler.handle(Future.succeededFuture(new JsonObject()
                        .put("result", new JsonArray().add(new JsonObject().put("id", "member")))));
            }
        };
        var completed = new CompletableFuture<AsyncResult<JsonArray>>();
        client.waitForJoinResult(TOKEN, 1_000, 5_000, completed::complete);

        var result = completed.get(2, SECONDS);
        assertTrue(result.succeeded());
        assertEquals("member", result.result().getJsonObject(0).getString("id"));
    }

    @Test void legacyOverrideRetryDoesNotExtendTheDeadline() throws Exception {
        var group = new NioEventLoopGroup(1);
        try {
            var calls = new AtomicInteger();
            var client = new HttpDiscoveryClientV2(null) {
                @Override public void requestJoinStatus(String token, Handler<AsyncResult<JsonObject>> handler) {
                    calls.incrementAndGet();
                    handler.handle(Future.succeededFuture(new JsonObject(PENDING)));
                }
            };
            client.useClientGroup(group);
            var timed = new JoinCompletion();
            client.waitForJoinResult(TOKEN, 2_000, 150, timed::complete);

            timed.assertTimeout(150);
            assertEquals(1, calls.get());
        } finally {
            stop(group);
        }
    }

    @Test void legacyOverrideCannotDeliverALateSuccess() throws Exception {
        var group = new NioEventLoopGroup(1);
        try {
            var callback = new CompletableFuture<Handler<AsyncResult<JsonObject>>>();
            var client = new HttpDiscoveryClientV2(null) {
                @Override public void requestJoinStatus(String token, Handler<AsyncResult<JsonObject>> handler) {
                    callback.complete(handler);
                }
            };
            client.useClientGroup(group);
            var timed = new JoinCompletion();
            client.waitForJoinResult(TOKEN, 2_000, 600, timed::complete);

            var late = callback.get(1, SECONDS);
            timed.assertTimeout(600);
            late.handle(Future.succeededFuture(new JsonObject(RESULT)));
            assertNull(timed.results.poll(300, MILLISECONDS), "The late result triggered another callback");
        } finally {
            stop(group);
        }
    }

    @Test void negotiatedShortHoldKeepsTheLegacyPollingCadence() throws Exception {
        try (var fixture = new StatusPeer(600)) {
            var completed = new CompletableFuture<AsyncResult<JsonArray>>();
            waitForJoin(fixture.client, 1_000, 5_000, true, completed::complete);
            long firstAt;
            try (var first = fixture.takeStatus()) {
                firstAt = first.observedAt;
                assertEquals(500L, first.waitMillis());
                assertEquals("close", first.request.headers.get("connection").toLowerCase(Locale.ROOT));
                MILLISECONDS.sleep(500);
                first.reply(202, "{\"status\":\"pending\",\"waited\":true}");
            }
            try (var second = fixture.takeStatus()) {
                long gap = elapsed(firstAt, second.observedAt);
                assertTrue(gap >= 900, "Status requests arrived " + gap + " ms apart");
                second.reply(200, RESULT);
            }
            assertTrue(completed.get(3, SECONDS).succeeded());
        }
    }

    @Test void silentLegacyStatusTimesOutAndClosesItsSocket() throws Exception {
        checkDeadline(false, false);
    }

    @Test void incompleteLegacyStatusBodyDoesNotCancelTheDeadline() throws Exception {
        checkDeadline(false, true);
    }

    @Test void silentNegotiatedStatusTimesOutAndClosesItsSocket() throws Exception {
        checkDeadline(true, false);
    }

    @Test void incompleteNegotiatedStatusBodyDoesNotCancelTheDeadline() throws Exception {
        checkDeadline(true, true);
    }

    @Test void legacyPendingResponseKeepsTheOriginalDeadlineForTheSecondRequest() throws Exception {
        checkDeadlineAfterPending(false);
    }

    @Test void negotiatedPendingResponseKeepsTheOriginalDeadlineForTheSecondRequest() throws Exception {
        checkDeadlineAfterPending(true);
    }

    @Test void stalledTlsHandshakeIsIncludedInTheLegacyJoinDeadline() throws Exception {
        checkTlsDeadline(false);
    }

    @Test void stalledTlsHandshakeIsIncludedInTheNegotiatedJoinDeadline() throws Exception {
        checkTlsDeadline(true);
    }

    private static void checkTlsDeadline(boolean negotiated) throws Exception {
        try (var fixture = new StatusPeer(5_000)) {
            fixture.config.setSsl(true);
            fixture.config.setSslHandshakeTimeout(5);
            fixture.client.setDiscoveryURL(URI.create("https://" + HOST + ":" + fixture.listener.getLocalPort() + "/").toURL());
            var completed = new JoinCompletion();
            waitForJoin(fixture.client, 500, 600, negotiated, completed::complete);
            try (var peer = fixture.listener.accept()) {
                peer.setSoTimeout(1_500);
                var input = peer.getInputStream();
                var header = input.readNBytes(5);
                assertEquals(5, header.length, "The local peer did not receive a TLS record");
                assertEquals(22, Byte.toUnsignedInt(header[0]), "Expected the initial TLS handshake");
                int length = (Byte.toUnsignedInt(header[3]) << 8) | Byte.toUnsignedInt(header[4]);
                assertEquals(length, input.readNBytes(length).length);
                completed.assertTimeout(600);
                assertTlsPeerClosed(peer, input,
                        completed.started + MILLISECONDS.toNanos(600 + TIMING_TOLERANCE_MS));
            }
            assertNoRetry(fixture, completed);
        }
    }

    private static void assertTlsPeerClosed(Socket peer, InputStream input, long deadline) throws IOException {
        boolean canceled = false;
        boolean notified = false;
        for (;;) {
            int contentType;
            try {
                contentType = readBeforeTlsCloseDeadline(peer, input, deadline);
            } catch (SocketException resetByPeer) {
                // A reset between complete records also closes the transport.
                return;
            }
            if (contentType == -1) return;

            assertFalse(notified, "Unexpected TLS data after close_notify");
            assertEquals(21, contentType, "Expected a TLS alert before transport closure");
            assertEquals(3, readBeforeTlsCloseDeadline(peer, input, deadline), "Incomplete or invalid TLS alert version");
            int minorVersion = readBeforeTlsCloseDeadline(peer, input, deadline);
            assertTrue(minorVersion >= 1 && minorVersion <= 3, "Incomplete or invalid TLS alert version");
            assertEquals(0, readBeforeTlsCloseDeadline(peer, input, deadline), "Invalid TLS alert length");
            assertEquals(2, readBeforeTlsCloseDeadline(peer, input, deadline), "Expected one complete TLS alert");
            assertEquals(1, readBeforeTlsCloseDeadline(peer, input, deadline), "Expected a TLS warning before closure");
            int description = readBeforeTlsCloseDeadline(peer, input, deadline);
            if (description == 90) { // user_canceled
                assertFalse(canceled, "Duplicate TLS user_canceled alert");
                canceled = true;
            } else {
                assertEquals(0, description, "Expected TLS close_notify or user_canceled before closure");
                notified = true;
            }
        }
    }

    private static int readBeforeTlsCloseDeadline(Socket peer, InputStream input, long deadline) throws IOException {
        long remaining = deadline - System.nanoTime();
        assertTrue(remaining > 0, "The TLS transport outlived the handshake deadline and tolerance");
        peer.setSoTimeout((int) Math.max(1, NANOSECONDS.toMillis(remaining)));
        try {
            return input.read();
        } finally {
            assertTrue(System.nanoTime() - deadline <= 0, "The TLS transport outlived the handshake deadline and tolerance");
        }
    }

    @Test void slowTlsPreparationDoesNotExtendTheLegacyJoinDeadline() throws Exception {
        checkTlsPreparationDeadline(false);
    }

    @Test void slowTlsPreparationDoesNotExtendTheNegotiatedJoinDeadline() throws Exception {
        checkTlsPreparationDeadline(true);
    }

    private void checkTlsPreparationDeadline(boolean negotiated) throws Exception {
        var tls = TestTls.create(storage);
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var prepared = new CompletableFuture<Void>();
        try (var fixture = new StatusPeer(5_000)) {
            var trust = new JksConfig() {
                @Override public KeyStoreConfig copy() {
                    return this;
                }

                @Override public KeyStoreHelper helper() {
                    entered.complete(null);
                    release.join();
                    try {
                        return super.helper();
                    } finally {
                        prepared.complete(null);
                    }
                }
            };
            trust.setKeySotoreFile(tls.store).setPassword(tls.password);
            fixture.config.setTrustStoreConfig(trust);
            fixture.config.setSsl(true);
            fixture.client.setDiscoveryURL(URI.create("https://" + HOST + ":" + fixture.listener.getLocalPort() + "/").toURL());

            var completed = new JoinCompletion();
            var returned = new CompletableFuture<Void>();
            Thread.startVirtualThread(() -> {
                try {
                    waitForJoin(fixture.client, 500, 600, negotiated, completed::complete);
                    returned.complete(null);
                } catch (Exception | AssertionError failure) {
                    entered.completeExceptionally(failure);
                    returned.completeExceptionally(failure);
                }
            });
            try {
                entered.get(2, SECONDS);
                completed.assertTimeout(600);
                assertFalse(prepared.isDone(), "TLS preparation finished before the independent join timeout");
            } finally {
                release.complete(null);
                returned.get(2, SECONDS);
                if (entered.isDone() && !entered.isCompletedExceptionally()) prepared.get(2, SECONDS);
            }
            assertNoRetry(fixture, completed, 1_200);
        }
    }

    @Test void stoppingTheApplicationLoopDuringARetryDelayCompletesTheJoinOnce() throws Exception {
        int intervalMs = 1_400;
        int budgetMs = 2_500;
        try (var fixture = new StatusPeer(5_000)) {
            var applicationLoop = fixture.context.getContextEventLoopGroup();
            applicationLoop.submit(() -> {}).get(2, SECONDS);
            var completed = new JoinCompletion();
            waitForJoin(fixture.client, intervalMs, budgetMs, false, completed::complete);
            try (var first = fixture.takeStatus()) {
                assertWaitRequest(first, false);
                first.reply(202, PENDING);
                first.wire.assertEof();
            }

            long shutdownStarted = System.nanoTime();
            assertTrue(elapsed(completed.started, shutdownStarted) < intervalMs, "The first reply missed the retry delay window");
            applicationLoop.shutdownGracefully(0, 2, SECONDS).get(1, SECONDS);
            assertTrue(applicationLoop.isTerminated(), "The application event loop did not stop");
            assertFalse(fixture.group.isShuttingDown(), "The separate HTTP event loop stopped with the application loop");

            var terminal = completed.results.poll(850, MILLISECONDS);
            assertNotNull(terminal, "The join had no terminal callback when its application event loop stopped");
            assertTrue(terminal.result.failed(), "Stopping the application event loop completed the join successfully");
            assertNotNull(terminal.result.cause(), "The terminal callback had no error");
            assertTrue(elapsed(shutdownStarted, terminal.observedAt) <= 850, "The terminal error was not delivered at shutdown");
            int remaining = (int) (budgetMs + TIMING_TOLERANCE_MS - elapsed(completed.started, System.nanoTime()));
            assertTrue(remaining > 0, "The join deadline passed before retry cleanup could be checked");
            assertNoRetry(fixture, completed, remaining);
        }
    }

    @Test void onlyPositiveHttpBudgetBeyondTheMarginCanAskForAWait() throws Exception {
        try (var fixture = new StatusPeer(1_000)) {
            for (int budget : new int[] {0, -1, 100, 101}) {
                fixture.config.setResponseTimeout(budget);
                var completed = new JoinCompletion();
                waitForJoin(fixture.client, 500, 2_000, true, completed::complete);
                try (var status = fixture.takeStatus()) {
                    var body = new JsonObject(status.request.body);
                    if (budget == 101) {
                        assertEquals(1L, body.getLong(WAIT), "HTTP timeout " + budget);
                    } else {
                        assertFalse(body.containsKey(WAIT), "HTTP timeout " + budget + " must omit waitMillis");
                    }
                    status.reply(200, RESULT);
                }
                var callback = completed.results.poll(2, SECONDS);
                assertNotNull(callback, "No result at HTTP timeout " + budget);
                assertTrue(callback.result.succeeded(), () -> String.valueOf(callback.result.cause()));
            }
        }
    }

    private static void checkDeadline(boolean negotiated, boolean partialBody) throws Exception {
        try (var peer = new StatusPeer(5_000)) {
            var completed = new JoinCompletion();
            waitForJoin(peer.client, 500, 600, negotiated, completed::complete);
            try (var request = peer.takeStatus()) {
                assertWaitRequest(request, negotiated);
                if (partialBody) request.startPartialResponse();
                completed.assertTimeout(600);
                request.tryLateSuccess(partialBody);
                request.wire.assertEof();
            }
            assertNoRetry(peer, completed);
        }
    }

    private static void checkDeadlineAfterPending(boolean negotiated) throws Exception {
        try (var peer = new StatusPeer(5_000)) {
            var completed = new JoinCompletion();
            waitForJoin(peer.client, 800, 2_000, negotiated, completed::complete);
            try (var first = peer.takeStatus()) {
                assertWaitRequest(first, negotiated);
                first.reply(202, PENDING);
                first.wire.assertEof();
            }
            try (var second = peer.takeStatus()) {
                long arrival = elapsed(completed.started, second.observedAt);
                assertTrue(arrival >= 500 && arrival <= 1_750, "Second request arrived at " + arrival + " ms");
                second.startPartialResponse();
                completed.assertTimeout(2_000);
                second.tryLateSuccess(true);
                second.wire.assertEof();
            }
            assertNoRetry(peer, completed);
        }
    }

    private static void waitForJoin(HttpDiscoveryClientV2 client, long interval, long deadline, boolean negotiated,
            Handler<AsyncResult<JsonArray>> handler) throws Exception {
        if (!negotiated) {
            client.waitForJoinResult(TOKEN, interval, deadline, handler);
            return;
        }
        // Resolve the package-private negotiated overload at runtime so the unchanged
        // implementation compiles and reports the absent feature separately.
        var method = assertDoesNotThrow(() -> HttpDiscoveryClientV2.class.getDeclaredMethod(
                "waitForJoinResult", String.class, long.class, long.class, long.class, Handler.class),
                "The negotiated status path is missing");
        method.invoke(client, TOKEN, interval, deadline, 2_000L, handler);
    }

    private static void assertWaitRequest(StatusRequest request, boolean negotiated) {
        if (negotiated) assertTrue(request.waitMillis() > 0);
        else assertFalse(new JsonObject(request.request.body).containsKey(WAIT));
    }

    private static void assertNoRetry(StatusPeer peer, JoinCompletion completed) throws Exception {
        assertNoRetry(peer, completed, 550);
    }

    private static void assertNoRetry(StatusPeer peer, JoinCompletion completed, int observationMs) throws Exception {
        peer.listener.setSoTimeout(observationMs);
        assertThrows(SocketTimeoutException.class, () -> {
            try (var extra = peer.listener.accept()) {
                fail("An extra status connection opened after the deadline");
            }
        });
        assertNull(completed.results.poll(), "The join completed more than once");
        assertFalse(peer.group.isShuttingDown(), "A join timeout stopped the shared event loop");
    }


    @Test void legacyStatusCodesAndKeepAliveArePreserved() throws Exception {
        try (var coordinator = new Coordinator(storage, 30_000)) {
            assertTrue(coordinator.offer().body.containsKey("members"), "The first offer must retain members");
            var queued = coordinator.offer();
            assertFalse(queued.body.containsKey("members"), "A queued offer does not have members yet");
            try (var connection = coordinator.connect()) {
                for (int index = 0; index < 2; index++) {
                    connection.probe(coordinator.cluster);
                    assertEquals(200, connection.response().code);
                }
                connection.status(queued.token(), 2_000L, false);
                assertPending(connection.response(), false);
                connection.assertEof();
            }
            try (var unknown = coordinator.connect(); var invalid = coordinator.connect()) {
                unknown.status("unknown-token", 2_000L, true);
                assertEquals(404, unknown.response().code);
                invalid.post(ROOT + "/joinStatus", "{}", true);
                assertEquals(400, invalid.response().code);
            }
            assertEquals("pending", coordinator.discovery.getJoinStatus(queued.token()).getString("status"));
        }
    }

    @Test void activationCompletesARealHeldResponseAndDuplicateOnAnotherChannelIsImmediate() throws Exception {
        try (var coordinator = new Coordinator(storage, 1_400)) {
            var first = coordinator.offer();
            var queued = coordinator.offer();
            assertTrue(coordinator.discovery.isJoinActive(first.token()));

            try (var held = coordinator.connect()) {
                long started = System.nanoTime();
                held.status(queued.token(), 2_000L, true);
                held.assertNoResponse(125);
                assertEquals(2_000L, queued.body.getLong(CAPABILITY));
                try (var duplicate = coordinator.connect()) {
                    duplicate.status(queued.token(), 2_000L, true);
                    assertPending(duplicate.response(), false);
                }
                var reply = held.response();
                assertTrue(elapsed(started, System.nanoTime()) < 1_850,
                        "The server waited for the holding limit after activating the attempt");
                assertEquals(202, reply.code);
                assertEquals(queued.token(), reply.body.getString("token"));
                assertEquals("connecting", reply.body.getString("status"));
                assertEquals(Boolean.TRUE, reply.body.getBoolean("waited"));
                assertNotNull(reply.body.getJsonArray("result"));
                held.assertEof();
            }
            try (var status = coordinator.connect()) {
                status.status(first.token(), null, true);
                assertEquals(404, status.response().code);
            }
            assertTrue(coordinator.discovery.isJoinActive(queued.token()));
        }
    }

    @Test void disconnectReleasesOnlyTheStatusWait() throws Exception {
        try (var coordinator = new Coordinator(storage, 30_000)) {
            coordinator.offer();
            var queued = coordinator.offer();
            try (var held = coordinator.connect()) {
                held.status(queued.token(), 2_000L, true);
                held.assertNoResponse(125);
            }

            assertPending(coordinator.waitForSlot(queued.token()), true);
            assertEquals("pending", coordinator.discovery.getJoinStatus(queued.token()).getString("status"));
        }
    }

    @Test void aCompletedHoldIsClampedToTwoSecondsAndAllowsASecondWait() throws Exception {
        try (var coordinator = new Coordinator(storage, 30_000)) {
            coordinator.offer();
            var queued = coordinator.offer();
            try (var held = coordinator.connect()) {
                long started = System.nanoTime();
                held.status(queued.token(), Long.MAX_VALUE, true);
                assertPending(held.response(), true);
                assertTimer(2_000, elapsed(started, System.nanoTime()));
                held.assertEof();
            }

            assertPending(coordinator.waitForSlot(queued.token()), true);
        }
    }

    @Test void stopCancelsActiveAndQueuedTimeoutsBeforeClosingTheClientLoop() throws Exception {
        record JoinAtShutdown(boolean tracked, boolean cancelled) {}
        var timers = new LinkedHashMap<String, ScheduledFuture<?>>();
        var observed = new ArrayList<JoinAtShutdown>();
        // Observe each timeout before Netty's own shutdown can cancel it.
        Consumer<HttpDiscoveryV2> capture = discovery -> timers.forEach((token, timer) ->
                observed.add(new JoinAtShutdown(discovery.getJoinStatus(token) != null, timer.isCancelled())));
        try (var coordinator = new Coordinator(storage, 30_000, 0, 0, "stop-" + UUID.randomUUID(), null, false, capture)) {
            var discovery = coordinator.discovery;
            var active = coordinator.offer().token();
            var queued = coordinator.offer().token();
            assertTrue(discovery.isJoinActive(active));
            assertEquals("pending", discovery.getJoinStatus(queued).getString("status"));
            for (var token : List.of(active, queued)) {
                var timer = joinTimeout(discovery, token);
                assertFalse(timer.isDone());
                timers.put(token, timer);
            }

            HttpDiscoveryJoinStatusTest.<Void>await(discovery::stop);
            HttpDiscoveryJoinStatusTest.<Void>await(discovery::stop);
            var cleared = new JoinAtShutdown(false, true);
            assertEquals(List.of(cleared, cleared), observed);
        }
    }

    private static ScheduledFuture<?> joinTimeout(HttpDiscoveryV2 discovery, String token)
            throws ReflectiveOperationException {
        synchronized (discovery) {
            var joins = HttpDiscoveryV2.class.getDeclaredField("joinsByToken");
            joins.setAccessible(true);
            var attempt = ((Map<?, ?>) joins.get(discovery)).get(token);
            var expiry = attempt.getClass().getDeclaredField("expiry");
            expiry.setAccessible(true);
            return (ScheduledFuture<?>) expiry.get(attempt);
        }
    }

    @Test void stopDisposesHeldResponsesAndRestartDoesNotReviveOldTokens() throws Exception {
        int port;
        int communicationPort;
        String cluster = "discovery-restart-" + UUID.randomUUID();
        String previousToken;
        try (var coordinator = new Coordinator(storage, 30_000, cluster, null, false)) {
            port = coordinator.port;
            communicationPort = coordinator.communicationPort;
            coordinator.offer();
            previousToken = coordinator.offer().token();
            try (var held = coordinator.connect()) {
                held.status(previousToken, 2_000L, true);
                held.assertNoResponse(125);
                coordinator.close();

                var received = held.readOrEof();
                if (received != null) {
                    assertEquals(previousToken, received.body.getString("token"));
                    held.assertEof();
                }
                assertNull(coordinator.discovery.getJoinStatus(previousToken));
            }
        }

        try (var rebound = new Coordinator(storage, 30_000, port, communicationPort, cluster, null, false);
                var old = rebound.connect()) {
            assertEquals(port, rebound.port);
            assertEquals(communicationPort, rebound.communicationPort);
            old.status(previousToken, 2_000L, true);
            assertEquals(404, old.response().code);
            var current = rebound.offer();
            assertTrue(rebound.discovery.isJoinActive(current.token()));
            assertNotEquals(previousToken, current.token());
        }
    }

    @Test void fourQueuedMembersCanWait() throws Exception {
        checkCapacity(4);
    }

    @Test void sixteenQueuedMembersCanWait() throws Exception {
        checkCapacity(16);
    }

    @Test void thirtyTwoDistinctTokensFitTheCoordinatorBudget() throws Exception {
        checkCapacity(32);
    }

    @Test void theThirtyThirdWaitGetsAnImmediatePendingResponse() throws Exception {
        checkCapacity(33);
    }

    @Test void saturationPreservesQueuedTokensAndSlotsReturnAfterTheWrites() throws Exception {
        checkCapacity(64);
    }

    private void checkCapacity(int requested) throws Exception {
        try (var coordinator = new Coordinator(storage, 30_000)) {
            var active = coordinator.offer();
            var offers = new ArrayList<Offer>();
            for (int index = 0; index < requested; index++) {
                offers.add(coordinator.offer());
            }
            var held = new ArrayList<Wire>();
            int promotionCount = Math.min(32, requested);
            try {
                for (int index = 0; index < promotionCount; index++) {
                    var wire = coordinator.connect();
                    held.add(wire);
                    wire.status(offers.get(index).token(), 2_000L, true);
                }
                held.getLast().assertNoResponse(125);
                for (int index = promotionCount; index < requested; index++) {
                    try (var overflow = coordinator.connect()) {
                        overflow.socket.setSoTimeout(700);
                        overflow.status(offers.get(index).token(), 2_000L, true);
                        var reply = overflow.response();
                        assertPending(reply, false);
                        assertEquals(offers.get(index).token(), reply.body.getString("token"));
                    }
                }
                for (int index = 0; index < promotionCount; index++) {
                    var reply = held.get(index).response();
                    assertPending(reply, true);
                    assertEquals(offers.get(index).token(), reply.body.getString("token"));
                    held.get(index).assertEof();
                }
                assertTrue(coordinator.discovery.isJoinActive(active.token()));
                for (var offer : offers) {
                    assertEquals("pending", coordinator.discovery.getJoinStatus(offer.token()).getString("status"));
                }
                assertPending(coordinator.waitForSlot(offers.getLast().token()), true);
            } finally {
                closeAll(held);
            }
        }
    }


    @Test void ordinaryDocumentationAndDiscoveryShareThePlainListener() throws Exception {
        checkDocumentation(false, false);
    }

    @Test void ordinaryDocumentationAndDiscoveryShareTheTlsListener() throws Exception {
        checkDocumentation(true, false);
    }

    @Test void deferredStatusOwnsThePlainChannelBeforeDocumentationDispatch() throws Exception {
        checkDocumentation(false, true);
    }

    @Test void deferredStatusOwnsTheTlsChannelBeforeDocumentationDispatch() throws Exception {
        checkDocumentation(true, true);
    }

    private void checkDocumentation(boolean tls, boolean hold) throws Exception {
        var credentials = tls ? TestTls.mutual(storage) : null;
        // The member holding the first admission and the waiting member have distinct TLS identities.
        var first = tls && hold ? credentials.otherMember("first") : credentials;
        try (var coordinator = new Coordinator(storage, 30_000,
                "discovery-docs-" + UUID.randomUUID(), credentials, true)) {
            var requestsReachingDocs = new AtomicInteger();
            var paths = new LinkedBlockingQueue<String>();
            coordinator.onChannel(channel -> {
                assertNotNull(channel.get("discoveryDocs"), "Discovery documentation callback was not installed");
                channel.addBefore("discoveryDocs", "observeDocsDispatch", new ChannelInboundHandlerAdapter() {
                    @Override public void channelRead(ChannelHandlerContext context, Object message) {
                        if (message instanceof HttpRequest request) {
                            paths.add(request.uri());
                            if (request.uri().equals(ROOT + "/docs/")) requestsReachingDocs.incrementAndGet();
                        }
                        context.fireChannelRead(message);
                    }
                });
            });
            try (var docs = docsClient(credentials)) {
                var uri = URI.create((tls ? "https://" : "http://") + HOST + ":" + coordinator.port + ROOT + "/docs/");
                var request = java.net.http.HttpRequest.newBuilder(uri).timeout(java.time.Duration.ofSeconds(3)).GET().build();
                var reply = docs.send(request, java.net.http.HttpResponse.BodyHandlers.ofString(UTF_8));
                assertEquals(200, reply.statusCode());
                assertTrue(reply.headers().firstValue("content-type").orElse("").startsWith("text/html"));
                assertTrue(reply.body().toLowerCase(Locale.ROOT).contains("<html"));
            }
            assertEquals(1, requestsReachingDocs.get());
            if (!hold) return;

            coordinator.offer(first);
            var queued = coordinator.offer();
            paths.clear();
            try (var status = coordinator.connect()) {
                status.status(queued.token(), 2_000L, true);
                assertEquals(ROOT + "/joinStatus", paths.poll(1, SECONDS));
                status.assertNoResponse(125);
                status.get(ROOT + "/docs/");
                var response = status.read();
                if (response != null) {
                    assertFalse(response.headers.getOrDefault("content-type", "").startsWith("text/html"));
                    status.assertEof();
                }
            }
            assertEquals(1, requestsReachingDocs.get(), "A second request reached documentation during the status hold");
            assertTrue(paths.isEmpty(), "A second request reached the HTTP application");
            assertPending(coordinator.waitForSlot(queued.token()), true);
        }
    }

    private static java.net.http.HttpClient docsClient(TestTls credentials) {
        var builder = java.net.http.HttpClient.newBuilder().version(java.net.http.HttpClient.Version.HTTP_1_1);
        if (credentials != null) builder.sslContext(credentials.context);
        return builder.build();
    }

    @Test void aPreviousUnfinishedResponseKeepsAnotherStatusImmediate() throws Exception {
        try (var coordinator = new Coordinator(storage, 30_000)) {
            coordinator.offer();
            var queued = coordinator.offer();
            var gate = new WriteGate(2);
            coordinator.onChannel(channel -> gate.install(channel));

            try (var connection = coordinator.connect()) {
                connection.probe(coordinator.cluster);
                var previous = gate.take(1_000);
                connection.status(queued.token(), 2_000L, true);
                var next = gate.take(400);
                previous.release();
                next.release();
                assertEquals(200, connection.response().code);
                assertPending(connection.response(), false);
            }
        }
    }

    @Test void writtenButUnfinishedResponsesKeepAllThirtyTwoSlotsAndWriteFailureFreesOne() throws Exception {
        try (var coordinator = new Coordinator(storage, 30_000)) {
            coordinator.offer();
            var tokens = new ArrayList<String>();
            for (int index = 0; index < 33; index++) {
                tokens.add(coordinator.offer().token());
            }
            var gate = new WriteGate(32);
            coordinator.onChannel(channel -> gate.install(channel));
            var sockets = new ArrayList<Wire>();
            try {
                for (int index = 0; index < 32; index++) {
                    var wire = coordinator.connect();
                    sockets.add(wire);
                    wire.status(tokens.get(index), 350L, true);
                }
                sockets.getLast().assertNoResponse(90);
                var unfinished = new ArrayList<DelayedWrite>();
                for (int index = 0; index < 32; index++) {
                    unfinished.add(gate.take(1_000));
                }
                try (var overflow = coordinator.connect()) {
                    overflow.status(tokens.getLast(), 2_000L, true);
                    assertPending(overflow.response(), false);
                }
                unfinished.getFirst().fail();
                assertPending(coordinator.waitForSlot(tokens.getLast()), true);
            } finally {
                closeAll(sockets);
            }
        }
    }

    @Test void aStalledWriteIsDisposedAtTheAbsoluteResourceDeadline() throws Exception {
        try (var coordinator = new Coordinator(storage, 30_000)) {
            coordinator.offer();
            var queued = coordinator.offer();
            var gate = new WriteGate(1);
            coordinator.onChannel(channel -> gate.install(channel));
            try (var socket = coordinator.connect()) {
                long started = System.nanoTime();
                socket.status(queued.token(), 2_000L, true);
                socket.assertNoResponse(90);
                gate.take(2_250);
                int remaining = (int) Math.max(1, 2_250 + TIMING_TOLERANCE_MS - elapsed(started, System.nanoTime()));
                socket.socket.setSoTimeout(remaining);
                assertDoesNotThrow(socket::assertEof, "The stalled status write outlived the absolute resource deadline");
                assertTimer(2_250, elapsed(started, System.nanoTime()));
                assertPending(coordinator.waitForSlot(queued.token()), true);
            }
        }
    }

    private static void closeAll(ArrayList<Wire> wires) throws IOException {
        IOException cleanup = null;
        for (var wire : wires) {
            try {
                wire.close();
            } catch (IOException failure) {
                if (cleanup == null) cleanup = failure;
                else cleanup.addSuppressed(failure);
            }
        }
        if (cleanup != null) throw cleanup;
    }

    private record TestTls(Path store, String password, SSLContext context, LocalClusterTls cluster) {
        static TestTls mutual(Path storage) throws Exception {
            var cluster = new LocalClusterTls(storage);
            return new TestTls(null, null, cluster.client(cluster.member), cluster);
        }

        TestTls otherMember(String name) throws Exception {
            return new TestTls(null, null, cluster.client(cluster.identity(name, cluster.clusterId)), cluster);
        }

        static TestTls create(Path storage) throws Exception {
            String password = UUID.randomUUID().toString();
            Path store = storage.resolve("discovery-status.jks");
            String executable = System.getProperty("os.name").startsWith("Windows") ? "keytool.exe" : "keytool";
            var keytool = Path.of(System.getProperty("java.home"), "bin", executable);
            var command = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "discovery-status",
                    "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "SAN=ip:127.0.0.1",
                    "-validity", "2", "-storetype", "JKS", "-keystore", store.toString(),
                    "-storepass", password, "-keypass", password, "-noprompt")
                    .redirectErrorStream(true).redirectOutput(storage.resolve("keytool.log").toFile()).start();
            try {
                assertTrue(command.waitFor(20, SECONDS), "The TLS fixture did not generate an identity");
                assertEquals(0, command.exitValue(), "The TLS fixture identity generation failed");
            } finally {
                if (command.isAlive()) command.destroyForcibly();
            }
            var keys = KeyStore.getInstance("JKS");
            try (var input = Files.newInputStream(store)) {
                keys.load(input, password.toCharArray());
            }
            var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(keys);
            var context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return new TestTls(store, password, context, null);
        }

        Socket connect(int port) throws IOException {
            var socket = (SSLSocket) context.getSocketFactory().createSocket(HOST, port);
            try {
                socket.setSoTimeout(3_000);
                var parameters = socket.getSSLParameters();
                parameters.setEndpointIdentificationAlgorithm("HTTPS");
                socket.setSSLParameters(parameters);
                socket.startHandshake();
                return socket;
            } catch (IOException | RuntimeException failure) {
                socket.close();
                throw failure;
            }
        }
    }

    private static final class WriteGate {
        final AtomicInteger remaining;
        final BlockingQueue<DelayedWrite> writes = new LinkedBlockingQueue<>();
        WriteGate(int count) {
            remaining = new AtomicInteger(count);
        }

        void install(ChannelPipeline pipeline) {
            pipeline.addAfter("responseEncoder", "observePendingStatusWrite", new ChannelOutboundHandlerAdapter() {
                @Override public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                    if (message instanceof HttpResponse response && (response.status().code() == 200 || response.status().code() == 202)) {
                        if (remaining.getAndUpdate(current -> Math.max(0, current - 1)) > 0) {
                            var delayed = new DelayedWrite(context, message, promise);
                            context.channel().closeFuture().addListener(ignored -> delayed.failAfterClose());
                            writes.add(delayed);
                            return;
                        }
                    }
                    context.write(message, promise);
                }
            });
        }

        DelayedWrite take(int milliseconds) throws InterruptedException {
            var delayed = writes.poll(milliseconds, MILLISECONDS);
            assertNotNull(delayed, "The expected status response was not submitted for writing");
            return delayed;
        }
    }

    private static final class DelayedWrite {
        final ChannelHandlerContext context;
        final ChannelPromise promise;
        Object message;

        DelayedWrite(ChannelHandlerContext context, Object message, ChannelPromise promise) {
            this.context = context;
            this.message = message;
            this.promise = promise;
        }

        void release() throws Exception {
            context.executor().submit(() -> {
                if (message != null) {
                    var released = message;
                    message = null;
                    context.writeAndFlush(released, promise);
                }
            }).get(1, SECONDS);
        }

        void fail() throws Exception {
            context.executor().submit(this::failAfterClose).get(1, SECONDS);
        }

        void failAfterClose() {
            if (message == null) return;
            var discarded = message;
            message = null;
            ReferenceCountUtil.release(discarded);
            promise.tryFailure(new IOException("Test transport could not complete its write"));
        }
    }


    private static void observeChannels(HttpDiscoveryV2 discovery, Consumer<ChannelPipeline> observer)
            throws ReflectiveOperationException {
        var field = HttpDiscoveryV2.class.getDeclaredField("httpServer");
        field.setAccessible(true);
        var server = (HttpServer) field.get(discovery);
        var previous = server.getClientConnected();
        server.onClientConnected(socket -> {
            if (previous != null) previous.handle(socket);
            if (socket.attr(OBSERVATION_INSTALLED).setIfAbsent(Boolean.TRUE) != null) return;
            // Install the probe after Discovery has authenticated the peer and attached its HTTP handlers.
            var tls = socket.pipeline().get(io.netty.handler.ssl.SslHandler.class);
            if (tls == null) observer.accept(socket.pipeline());
            else tls.handshakeFuture().addListener(result -> {
                if (result.isSuccess()) observer.accept(socket.pipeline());
            });
        });
    }

    private static void assertPending(Reply reply, boolean waited) {
        assertEquals(202, reply.code);
        assertEquals("pending", reply.body.getString("status"));
        if (waited) assertEquals(Boolean.TRUE, reply.body.getBoolean("waited"));
        else assertFalse(reply.body.containsKey("waited"));
    }

    private static void assertTimer(long expected, long actual) {
        assertTrue(actual >= expected - 30 && actual <= expected + TIMING_TOLERANCE_MS,
                "Expected " + expected + " ms within timer tolerance, observed " + actual + " ms");
    }

    private static long elapsed(long started, long ended) {
        return NANOSECONDS.toMillis(ended - started);
    }

    private static AppRookConfig runtime() {
        var config = AppRookConfig.defaultConfig();
        config.setSecurityProfile(SecurityProfile.DEVELOPMENT);
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return config;
    }

    private static void stop(EventLoopGroup group) {
        group.shutdownGracefully(0, 2, SECONDS).syncUninterruptibly();
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getByName(HOST))) {
            return socket.getLocalPort();
        }
    }

    private static JsonObject candidate(String cluster) {
        String id = UUID.randomUUID().toString();
        return new JsonObject().put("id", id).put("name", id).put("clusterName", cluster)
                .put("joinTime", System.nanoTime()).put("nodeType", NodeType.EventBusApp.value)
                .put("addresses", new JsonArray()).put("attributes", new JsonObject())
                .put("comAddress", new JsonObject().put("host", HOST).put("port", 1));
    }

    private static <T> T await(Consumer<Handler<AsyncResult<T>>> operation) throws Exception {
        var completed = new CompletableFuture<T>();
        operation.accept(result -> {
            if (result.succeeded()) completed.complete(result.result());
            else completed.completeExceptionally(result.cause());
        });
        return completed.get(10, SECONDS);
    }

    private record Callback(AsyncResult<JsonArray> result, long observedAt) {}

    private static final class JoinCompletion {
        final long started = System.nanoTime();
        final BlockingQueue<Callback> results = new LinkedBlockingQueue<>();

        void complete(AsyncResult<JsonArray> result) {
            results.add(new Callback(result, System.nanoTime()));
        }

        void assertTimeout(long expected) throws Exception {
            long remaining = expected + TIMING_TOLERANCE_MS - elapsed(started, System.nanoTime());
            var callback = results.poll(Math.max(0, remaining), MILLISECONDS);
            assertNotNull(callback, "No join timeout arrived within " + (expected + TIMING_TOLERANCE_MS) + " ms");
            assertTrue(callback.result.failed(), "The join succeeded without a complete result");
            assertEquals("Join status timeout", callback.result.cause().getMessage());
            assertTimer(expected, elapsed(started, callback.observedAt));
        }
    }

    private record Offer(JsonObject body) {
        String token() {
            return body.getString("token");
        }
    }

    private static final class Coordinator implements AutoCloseable {
        final String cluster;
        final int port;
        final int communicationPort;
        final EventBusApplication app;
        final HttpDiscoveryV2 discovery;
        final TestTls tls;
        boolean stopped;

        Coordinator(Path storage, long activeTimeout) throws Exception {
            this(storage, activeTimeout, "discovery-status-" + UUID.randomUUID(), null, false);
        }

        Coordinator(Path storage, long activeTimeout, String cluster, TestTls tls, boolean docs) throws Exception {
            this(storage, activeTimeout, 0, 0, cluster, tls, docs);
        }

        Coordinator(Path storage, long activeTimeout, int httpPort, int tcpPort,
                String cluster, TestTls tls, boolean docs) throws Exception {
            this(storage, activeTimeout, httpPort, tcpPort, cluster, tls, docs, null);
        }

        Coordinator(Path storage, long activeTimeout, int httpPort, int tcpPort,
                String cluster, TestTls tls, boolean docs, Consumer<HttpDiscoveryV2> beforeClientStop) throws Exception {
            this.cluster = cluster;
            this.tls = tls;
            var runtime = runtime();
            runtime.setCachePersistenceDirectory(storage.toString());
            var listening = new HttpDiscoveryServerConfig().setHost(HOST).setPort(httpPort)
                    .setJoinTimeoutMillis(activeTimeout);
            listening.setWorkerThreads(1);
            var settings = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP)
                    .setHttpDiscoveryServerConfig(listening);
            if (docs) {
                listening.getAccessEntry().addHost(HOST);
                settings.setDocumentation(new DiscoveryDocumentationConfig(true, "discovery", "/docs", null, null, null));
            }
            var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(tcpPort, HOST));
            communication.getServerConfig().setWorkerThreads(1);
            app = beforeClientStop == null ? new EventBusApplication("coordinator", runtime)
                    : new EventBusApplication("coordinator", runtime) {
                @Override public void initAttributes(Map<String, Object> attributes) {
                    super.initAttributes(attributes);
                    cluster().setDiscoverySpi(new HttpDiscoveryV2(this, settings) {
                        @Override protected synchronized Future<Void> stopDiscoveryClients() {
                            beforeClientStop.accept(this);
                            return super.stopDiscoveryClients();
                        }
                    });
                }
            };
            var transport = new ClusterConfig(cluster).setCommunicationSpiConfig(communication)
                    .setDiscoverySpiConfig(settings);
            if (tls != null) {
                transport.setClusterId(tls.cluster.clusterId).setSslConfiguration(tls.cluster.settings(tls.cluster.coordinator));
            }
            app.setClusterConfig(transport);
            app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
            try {
                HttpDiscoveryJoinStatusTest.<EventBusApplication>await(app::deploy);
                discovery = (HttpDiscoveryV2) app.cluster().getDiscoverySpi();
                port = discovery.getHttpServer().getConfig().getPort();
                assertTrue(port > 0, "The HTTP listener must publish its bound port");
                var listeners = app.tcpServerDiagnostics().sample(app.id(), null).listeners().stream()
                        .filter(listener -> listener.kind() == TCPServer.Kind.CLUSTER_COMMUNICATION)
                        .toList();
                assertEquals(1, listeners.size(), "Expected one TCP communication listener");
                var bound = listeners.getFirst().boundAddress();
                assertNotNull(bound, "The TCP listener must publish its bound address");
                assertNotNull(bound.port(), "The TCP listener must publish its bound port");
                communicationPort = bound.port();
                assertTrue(communicationPort > 0);
                assertNotEquals(port, communicationPort, "HTTP and TCP must have distinct listeners");
            } catch (Exception | AssertionError failure) {
                try {
                    close();
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        Wire connect() throws IOException {
            return new Wire(tls == null ? new Socket(HOST, port) : tls.connect(port));
        }

        void onChannel(Consumer<ChannelPipeline> observer) throws ReflectiveOperationException {
            observeChannels(discovery, observer);
        }

        Offer offer() throws IOException {
            return offer(tls);
        }

        Offer offer(TestTls member) throws IOException {
            try (var wire = member == null ? connect() : new Wire(member.connect(port))) {
                wire.post(ROOT + "/joinRequest", new JsonArray().add(candidate(cluster)).encode(), true);
                var reply = wire.response();
                assertEquals(202, reply.code);
                assertEquals("accepted", reply.body.getString("status"));
                assertNotNull(reply.body.getString("token"));
                return new Offer(reply.body);
            }
        }

        Reply waitForSlot(String token) throws Exception {
            for (int attempt = 0; attempt < 10; attempt++) {
                try (var wire = connect()) {
                    wire.status(token, 75L, true);
                    var reply = wire.response();
                    if (Boolean.TRUE.equals(reply.body.getBoolean("waited"))) return reply;
                }
                MILLISECONDS.sleep(20);
            }
            return fail("The pending token did not regain a status wait");
        }

        @Override public void close() throws Exception {
            if (stopped) return;
            stopped = true;
            var contextGroup = app.getContextEventLoopGroup();
            var workerGroup = app.getWorkerEventLoopGroup();
            try {
                HttpDiscoveryJoinStatusTest.<Void>await(app::stopApplication);
            } finally {
                var contextStopped = contextGroup.shutdownGracefully(0, 2, SECONDS);
                var workerStopped = workerGroup.shutdownGracefully(0, 2, SECONDS);
                contextStopped.syncUninterruptibly();
                workerStopped.syncUninterruptibly();
                assertTrue(contextGroup.isTerminated(), "The coordinator context group did not terminate");
                assertTrue(workerGroup.isTerminated(), "The coordinator worker group did not terminate");
            }
        }
    }


    private static final class StatusPeer implements AutoCloseable {
        final ServerSocket listener = new ServerSocket(0, 8, InetAddress.getByName(HOST));
        final Context context = new Context(runtime()) {};
        final NioEventLoopGroup group = new NioEventLoopGroup(1);
        final HttpClientConfig config = new HttpClientConfig();
        final HttpDiscoveryClientV2 client = new HttpDiscoveryClientV2(context);

        StatusPeer(int responseTimeout) throws Exception {
            listener.setSoTimeout(3_000);
            config.setResponseTimeout(1_500);
            client.setHttpClientConfig(config);
            client.setDiscoveryURL(URI.create("http://" + HOST + ":" + listener.getLocalPort() + "/").toURL());
            client.useClientGroup(group);
            try {
                var warmed = new CompletableFuture<AsyncResult<JsonObject>>();
                client.requestJoinStatus("warm", warmed::complete);
                try (var request = take("/joinStatus")) {
                    assertEquals("warm", new JsonObject(request.request.body).getString("token"));
                    request.reply(200, RESULT);
                }
                var warm = warmed.get(3, SECONDS);
                assertTrue(warm.succeeded(), () -> String.valueOf(warm.cause()));
                config.setResponseTimeout(responseTimeout);
            } catch (Exception | AssertionError failure) {
                try {
                    close();
                } catch (Exception cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        StatusRequest take(String path) throws IOException {
            var wire = new Wire(listener.accept());
            try {
                var request = wire.read();
                assertNotNull(request, "Expected an HTTP request");
                assertEquals("POST " + path + " HTTP/1.1", request.firstLine);
                return new StatusRequest(wire, request, System.nanoTime());
            } catch (IOException | RuntimeException | AssertionError failure) {
                try {
                    wire.close();
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        StatusRequest takeStatus() throws IOException {
            var result = take("/joinStatus");
            try {
                assertEquals(TOKEN, new JsonObject(result.request.body).getString("token"));
                return result;
            } catch (RuntimeException | AssertionError failure) {
                try {
                    result.close();
                } catch (IOException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        @Override public void close() throws IOException {
            try {
                listener.close();
            } finally {
                stop(group);
                stop(context.getContextEventLoopGroup());
                stop(context.getWorkerEventLoopGroup());
            }
        }
    }

    private record StatusRequest(Wire wire, Message request, long observedAt) implements AutoCloseable {
        long waitMillis() {
            return new JsonObject(request.body).getLong(WAIT, 0L);
        }

        void reply(int code, String body) throws IOException {
            wire.write(responseHead(code, body) + body);
        }

        void startPartialResponse() throws IOException {
            wire.write(responseHead(200, RESULT) + RESULT.substring(0, 1));
        }

        void tryLateSuccess(boolean partial) {
            try {
                if (partial) wire.write(RESULT.substring(1));
                else reply(200, RESULT);
            } catch (IOException alreadyClosed) {
                // The client may close the socket before the peer writes again.
            }
        }

        @Override public void close() throws IOException {
            wire.close();
        }

        private static String responseHead(int code, String body) {
            return "HTTP/1.1 " + code + (code == 200 ? " OK" : " Accepted")
                    + "\r\nContent-Type: application/json\r\nConnection: close\r\nContent-Length: "
                    + body.getBytes(UTF_8).length + "\r\n\r\n";
        }
    }

    private record Message(String firstLine, Map<String, String> headers, String body) {}
    private record Reply(int code, JsonObject body) {}

    private static final class Wire implements AutoCloseable {
        final Socket socket;
        final BufferedInputStream input;

        Wire(Socket socket) throws IOException {
            this.socket = socket;
            socket.setSoTimeout(3_000);
            socket.setTcpNoDelay(true);
            input = new BufferedInputStream(socket.getInputStream());
        }

        void status(String token, Long milliseconds, boolean close) throws IOException {
            var payload = new JsonObject().put("token", token);
            if (milliseconds != null) payload.put(WAIT, milliseconds);
            post(ROOT + "/joinStatus", payload.encode(), close);
        }

        void post(String path, String body, boolean close) throws IOException {
            write("POST " + path + " HTTP/1.1\r\nHost: " + HOST + "\r\nContent-Type: application/json\r\n"
                    + "Content-Length: " + body.getBytes(UTF_8).length + "\r\nConnection: "
                    + (close ? "close" : "keep-alive") + "\r\n\r\n" + body);
        }

        void probe(String cluster) throws IOException {
            post(ROOT + "/discoveryRequest", new JsonObject().put("clusterName", cluster).encode(), false);
        }

        void get(String path) throws IOException {
            write("GET " + path + " HTTP/1.1\r\nHost: " + HOST + "\r\n\r\n");
        }

        void write(String bytes) throws IOException {
            socket.getOutputStream().write(bytes.getBytes(UTF_8));
            socket.getOutputStream().flush();
        }

        Reply response() throws IOException {
            var reply = readOrEof();
            assertNotNull(reply, "Expected a complete HTTP response");
            return reply;
        }

        Reply readOrEof() throws IOException {
            var response = read();
            if (response == null) return null;
            return new Reply(Integer.parseInt(response.firstLine.split(" ", 3)[1]), new JsonObject(response.body));
        }

        void assertNoResponse(int milliseconds) throws IOException {
            socket.setSoTimeout(milliseconds);
            try {
                assertThrows(SocketTimeoutException.class, input::read, "The status reply was not held");
            } finally {
                socket.setSoTimeout(3_000);
            }
        }

        void assertEof() throws IOException {
            assertNull(line(), "Expected the connection to close without another response");
        }

        Message read() throws IOException {
            var start = line();
            if (start == null) return null;
            var headers = new HashMap<String, String>();
            for (String header = requiredLine(); !header.isEmpty(); header = requiredLine()) {
                int colon = header.indexOf(':');
                if (colon <= 0) throw new IOException("Malformed HTTP header");
                headers.put(header.substring(0, colon).toLowerCase(Locale.ROOT), header.substring(colon + 1).strip());
            }
            var body = new ByteArrayOutputStream();
            if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) {
                for (int count = Integer.parseInt(requiredLine(), 16); count > 0;
                        count = Integer.parseInt(requiredLine(), 16)) {
                    body.write(bytes(count));
                    assertEquals("", requiredLine());
                }
                assertEquals("", requiredLine());
            } else {
                body.write(bytes(Integer.parseInt(headers.getOrDefault("content-length", "0"))));
            }
            return new Message(start, headers, body.toString(UTF_8));
        }

        private byte[] bytes(int count) throws IOException {
            byte[] received = input.readNBytes(count);
            if (received.length != count) throw new EOFException("Incomplete HTTP body");
            return received;
        }

        private String requiredLine() throws IOException {
            var next = line();
            if (next == null) throw new EOFException("Incomplete HTTP headers");
            return next;
        }

        private String line() throws IOException {
            var buffer = new ByteArrayOutputStream();
            for (int next = readByte(); next >= 0; next = readByte()) {
                if (next == '\r') {
                    if (input.read() != '\n') throw new IOException("Malformed HTTP line ending");
                    return buffer.toString(UTF_8);
                }
                buffer.write(next);
            }
            if (buffer.size() != 0) throw new EOFException("Incomplete HTTP line");
            return null;
        }

        private int readByte() throws IOException {
            try {
                return input.read();
            } catch (SocketException resetByPeer) {
                // An abrupt peer close is still a closed HTTP channel.
                return -1;
            }
        }

        @Override public void close() throws IOException {
            socket.close();
        }
    }

    /**
     * Runs separately packaged discoveries against each other. The arguments are the
     * test-output directory's parent for process evidence and the checked manifests
     * of the baseline and candidate distributions. A baseline alone runs P22.
     */
    public static final class PackageMatrix {
        private static final String OUTPUT = "B09 fixture ";
        private static final String LIVE_TOPIC = "b09-fixture.live";
        private static final String REMOVED_TOPIC = "b09-fixture.removed";

        public static void main(String[] args) throws Exception {
            if (args[0].equals("worker")) {
                runWorker(args);
                return;
            }
            Path output = Files.createDirectories(Path.of(args[0]));
            var base = Distribution.read(Path.of(args[1]));
            runPair(output.resolve("base-base"), base, base, base, false);
            if (args.length == 3) {
                var candidate = Distribution.read(Path.of(args[2]));
                assertNotEquals(base.source, candidate.source);
                assertNotEquals(base.web, candidate.web);
                assertNotEquals(base.core, candidate.core);
                runPair(output.resolve("candidate-candidate"), candidate, candidate, base, true);
                runPair(output.resolve("base-candidate"), base, candidate, base, false);
                runPair(output.resolve("candidate-base"), candidate, base, base, false);
            }
        }

        private static void runPair(Path output, Distribution coordinatorBuild, Distribution memberBuild,
                Distribution restoredBuild, boolean waits) throws Exception {
            Files.createDirectories(output);
            String cluster = "b09-package-pair-" + UUID.randomUUID();
            int port = freePort();
            try (var coordinator = new ProcessNode(output, "coordinator", coordinatorBuild, port, cluster);
                 var member = new ProcessNode(output, "member", memberBuild, port, cluster)) {
                coordinator.command("deploy");
                coordinator.command("block");
                member.send("deploy");
                coordinator.awaitObservation("queued", 1);
                member.result();
                coordinator.awaitObservation("statusSuccess", 1);
                    var wire = coordinator.command("observe");
                assertTrue(wire.getInteger("postStatus", 0) > 0, "The join did not use POST joinStatus");
                assertTrue(wire.getInteger("pending", 0) > 0, "The join never went through the queued state");
                assertEquals(waits, wire.getInteger("waited", 0) > 0, "Unexpected negotiated wakeup");
                assertEquals(waits ? 1 : 0, wire.getInteger("earlyCompletion", 0),
                        "The queued join should receive its result before the hold limit");
                assertEquals(waits, wire.getInteger("asked", 0) > 0, "Unexpected waitMillis on the wire");
                member.command("register");
                coordinator.awaitObservation("live", 1);
                assertEquals(0, coordinator.command("observe").getInteger("removed"));
                coordinator.close();

                try (var replacement = new ProcessNode(output, "restored", restoredBuild, port, cluster)) {
                    replacement.command("deploy");
                    replacement.awaitObservation("live", 1);
                    var reconnected = replacement.command("observe");
                    assertEquals(1, reconnected.getInteger("live"));
                    assertEquals(0, reconnected.getInteger("removed"));
                    assertEquals(0, reconnected.getInteger("blockers"));
                    Files.writeString(output.resolve("result.json"),
                            new JsonObject().put("coordinator", coordinator.identity)
                                    .put("member", member.identity).put("restored", replacement.identity)
                                    .put("wire", wire).put("reconnect", reconnected).encode());
                }
            }
        }

        private static void runWorker(String[] args) throws Exception {
            int port = Integer.parseInt(args[2]);
            String cluster = args[3];
            Path storage = Files.createDirectories(Path.of(args[4]));
            boolean member = args[1].equals("member");
            var settings = new DiscoveryConfig().setDiscoveryType(DiscoveryType.HTTP);
            if (member) {
                settings.setDiscoveryServerAddress("http://" + HOST + ":" + port + ROOT).setReconnectInterval(100);
            } else {
                var listener = new HttpDiscoveryServerConfig().setHost(HOST).setPort(port).setJoinTimeoutMillis(3_000);
                listener.setWorkerThreads(1);
                settings.setHttpDiscoveryServerConfig(listener);
            }
            var config = runtime();
            config.setCachePersistenceDirectory(storage.toString());
            var communication = new CommunicationSpiConfig(SocketAddress.inetSocketAddress(freePort(), HOST));
            communication.getServerConfig().setWorkerThreads(1);
            var clusterConfig = new ClusterConfig(cluster).setCommunicationSpiConfig(communication)
                    .setDiscoverySpiConfig(settings);
            clusterConfig.setConnectionLostDelay(150);
            var app = new EventBusApplication(args[1], config);
            app.setClusterConfig(clusterConfig);
            app.setEventBusConfig(new EventBusConfig().withAccessEntry(AccessEntry.any()));
            var traffic = new WireObservation();
            String blockerToken = null;
            boolean running = false;
            respond(new JsonObject().put("source", args[5]).put("pid", ProcessHandle.current().pid())
                    .put("java", Runtime.version().toString()).put("web", sourceOf(HttpDiscoveryV2.class))
                    .put("client", sourceOf(HttpDiscoveryClientV2.class)).put("core", sourceOf(Context.class)));
            try (var input = new java.io.BufferedReader(new java.io.InputStreamReader(System.in, UTF_8))) {
                for (String command; (command = input.readLine()) != null;) {
                    switch (command) {
                        case "deploy" -> {
                            HttpDiscoveryJoinStatusTest.<EventBusApplication>await(app::deploy);
                            running = true;
                            if (!member) {
                                observeChannels((HttpDiscoveryV2) app.cluster().getDiscoverySpi(), traffic::install);
                            }
                            respond(new JsonObject());
                        }
                        case "block" -> {
                            var discovery = (HttpDiscoveryV2) app.cluster().getDiscoverySpi();
                            blockerToken = discovery.enqueueJoinRequest(candidate(cluster));
                            assertTrue(discovery.isJoinActive(blockerToken));
                            respond(new JsonObject());
                        }
                        case "register" -> {
                            app.eventBus().consumer(LIVE_TOPIC, message -> message.replySuccess("b09-live"));
                            var removed = app.eventBus().consumer(REMOVED_TOPIC, ignored -> {});
                            app.eventBus().removeConsumerRegistration(removed);
                            respond(new JsonObject());
                        }
                        case "observe" -> {
                            var discovery = (HttpDiscoveryV2) app.cluster().getDiscoverySpi();
                            var subscriptions = discovery.getEventBusRegistryService().subscriptions();
                            respond(new JsonObject().put("postStatus", traffic.postStatus.get())
                                    .put("statusSuccess", traffic.statusSuccess.get()).put("pending", traffic.pending.get())
                                    .put("queued", traffic.queued.get()).put("waited", traffic.waited.get())
                                    .put("asked", traffic.asked.get()).put("earlyCompletion", traffic.earlyCompletion.get())
                                    .put("live", (int) subscriptions.stream().filter(row -> LIVE_TOPIC.equals(row.topic())).count())
                                    .put("removed", (int) subscriptions.stream().filter(row -> REMOVED_TOPIC.equals(row.topic())).count())
                                    .put("blockers", blockerToken == null || discovery.getJoinStatus(blockerToken) == null ? 0 : 1));
                        }
                        case "stop" -> {
                            if (running) HttpDiscoveryJoinStatusTest.<Void>await(app::stopApplication);
                            running = false;
                            respond(new JsonObject());
                            return;
                        }
                        default -> throw new IllegalArgumentException("Unknown fixture command");
                    }
                }
            } finally {
                try {
                    if (running) HttpDiscoveryJoinStatusTest.<Void>await(app::stopApplication);
                } finally {
                    stop(app.getContextEventLoopGroup());
                    stop(app.getWorkerEventLoopGroup());
                }
            }
        }

        private static JsonObject sourceOf(Class<?> type) throws Exception {
            Path jar = Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();
            assertTrue(Files.isRegularFile(jar), "A matrix worker loaded build classes instead of a JAR");
            var hash = java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(jar));
            return new JsonObject().put("path", jar.toString()).put("sha256", java.util.HexFormat.of().formatHex(hash));
        }

        private static void respond(JsonObject value) {
            System.out.println(OUTPUT + value.encode());
        }

        private record Distribution(String source, Path web, Path core, String classpath) {
            static Distribution read(Path manifest) throws IOException {
                var json = new JsonObject(Files.readString(manifest));
                String source = json.getString("sha");
                assertTrue(source.matches("[0-9a-f]{40}"), "Expected a complete source SHA");
                return new Distribution(source, Path.of(json.getString("web")).toRealPath(),
                        Path.of(json.getString("core")).toRealPath(), json.getString("classpath"));
            }
        }

        private static final class ProcessNode implements AutoCloseable {
            final Process process;
            final java.io.BufferedWriter input;
            final BlockingQueue<JsonObject> responses = new LinkedBlockingQueue<>();
            final JsonObject identity;
            boolean stopped;

            ProcessNode(Path output, String role, Distribution build, int port, String cluster) throws Exception {
                var tests = Path.of(HttpDiscoveryJoinStatusTest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
                String classpath = tests + java.io.File.pathSeparator + build.classpath;
                Path argfile = output.resolve(role + ".args");
                Files.writeString(argfile, "-cp\n\"" + classpath.replace('\\', '/') + "\"\n"
                        + PackageMatrix.class.getName() + "\nworker\n" + role + "\n" + port + "\n" + cluster
                        + "\n\"" + output.resolve(role).toString().replace('\\', '/') + "\"\n" + build.source + "\n");
                String java = ProcessHandle.current().info().command().orElseThrow();
                process = new ProcessBuilder(java, "@" + argfile).redirectErrorStream(true).start();
                input = process.outputWriter(UTF_8);
                Thread.ofVirtual().start(() -> readOutput(output.resolve(role + ".log")));
                try {
                    identity = result();
                    assertEquals(process.pid(), identity.getLong("pid"));
                    assertEquals(build.source, identity.getString("source"));
                    assertTrue(identity.getString("java").startsWith("21"));
                    assertEquals(build.web, Path.of(identity.getJsonObject("web").getString("path")));
                    assertEquals(build.web, Path.of(identity.getJsonObject("client").getString("path")));
                    assertEquals(build.core, Path.of(identity.getJsonObject("core").getString("path")));
                } catch (Exception | AssertionError failure) {
                    process.destroyForcibly();
                    throw failure;
                }
            }

            private void readOutput(Path log) {
                try (var stream = process.inputReader(UTF_8); var writer = Files.newBufferedWriter(log)) {
                    for (String line; (line = stream.readLine()) != null;) {
                        writer.write(line.replaceAll("(?i)\\btoken=[^\\s,]+", "token=<fixture>"));
                        writer.newLine();
                        if (line.startsWith(OUTPUT)) responses.add(new JsonObject(line.substring(OUTPUT.length())));
                    }
                } catch (IOException stopped) {
                    // No worker reply on an I/O failure; result() reports the missing reply.
                }
            }

            void send(String command) throws IOException {
                input.write(command);
                input.newLine();
                input.flush();
            }

            JsonObject command(String command) throws Exception {
                send(command);
                return result();
            }

            JsonObject result() throws InterruptedException {
                var reply = responses.poll(20, SECONDS);
                assertNotNull(reply, "A package matrix worker did not complete its command");
                return reply;
            }

            void awaitObservation(String field, int value) throws Exception {
                long started = System.nanoTime();
                do {
                    if (command("observe").getInteger(field, 0) == value) return;
                    MILLISECONDS.sleep(45);
                } while (elapsed(started, System.nanoTime()) < 8_000);
                fail("The package matrix did not observe " + field + "=" + value);
            }

            @Override public void close() throws Exception {
                if (stopped) return;
                stopped = true;
                try {
                    if (process.isAlive()) command("stop");
                    assertTrue(process.waitFor(10, SECONDS), "The stopped package worker did not exit");
                    assertEquals(0, process.exitValue());
                } finally {
                    if (process.isAlive()) {
                        process.destroyForcibly();
                        assertTrue(process.waitFor(5, SECONDS), "The package worker survived fixture cleanup");
                    }
                }
            }
        }
    }


    private static final class WireObservation {
        final AtomicInteger postStatus = new AtomicInteger();
        final AtomicInteger statusSuccess = new AtomicInteger();
        final AtomicInteger pending = new AtomicInteger();
        final AtomicInteger queued = new AtomicInteger();
        final AtomicInteger waited = new AtomicInteger();
        final AtomicInteger asked = new AtomicInteger();
        final AtomicInteger earlyCompletion = new AtomicInteger();

        void install(ChannelPipeline pipeline) {
            pipeline.addAfter("responseEncoder", "observeDiscoveryWire", new io.netty.channel.ChannelDuplexHandler() {
                String route;
                StringBuilder input;
                long requestAt;

                @Override public void channelRead(ChannelHandlerContext context, Object message) {
                    if (message instanceof HttpRequest request) {
                        route = request.uri();
                        if ((ROOT + "/joinStatus").equals(route)) {
                            assertEquals(io.netty.handler.codec.http.HttpMethod.POST, request.method());
                            postStatus.incrementAndGet();
                            requestAt = System.nanoTime();
                            input = new StringBuilder();
                        }
                    }
                    if (input != null && message instanceof io.netty.handler.codec.http.HttpContent part) {
                        input.append(part.content().toString(UTF_8));
                        if (part instanceof io.netty.handler.codec.http.LastHttpContent) {
                            if (new JsonObject(input.toString()).getLong(WAIT, 0L) > 0) asked.incrementAndGet();
                            input = null;
                        }
                    }
                    context.fireChannelRead(message);
                }

                @Override public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
                    if (message instanceof io.netty.handler.codec.http.FullHttpResponse response
                            && response.content().isReadable()) {
                        if ((ROOT + "/joinRequest").equals(route) && response.status().code() == 202) {
                            var body = new JsonObject(response.content().toString(UTF_8));
                            if (!body.containsKey("members")) queued.incrementAndGet();
                        }
                        if ((ROOT + "/joinStatus").equals(route)
                                && (response.status().code() == 202 || response.status().code() == 200)) {
                            var body = new JsonObject(response.content().toString(UTF_8));
                            if ("pending".equals(body.getString("status"))) pending.incrementAndGet();
                            if (body.getJsonArray("result") != null) statusSuccess.incrementAndGet();
                            if (Boolean.TRUE.equals(body.getBoolean("waited"))) {
                                waited.incrementAndGet();
                                if (body.getJsonArray("result") != null && elapsed(requestAt, System.nanoTime()) < 1_900) {
                                    earlyCompletion.incrementAndGet();
                                }
                            }
                        }
                    }
                    context.write(message, promise);
                }
            });
        }
    }


}
