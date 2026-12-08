package com.approok.web.http;

import static org.junit.jupiter.api.Assertions.*;
import static com.approok.web.http.ProxyTestSupport.*;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.json.Json;
import com.approok.core.json.JsonDecodeException;
import com.approok.web.config.GatewayConfig;
import com.approok.web.config.HttpClientConfig;
import io.netty.buffer.Unpooled;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.*;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.util.ReferenceCountUtil;

class HttpProxyLifecycleTest {
    @Test void badRequestDoesNotPoisonTheNextClientsPostConnection() throws Exception {
        assertPostAfterBadRequest(false);
    }

    @Test void legacyBadRequestWithoutCloseHeaderDoesNotPoisonTheNextPost() throws Exception {
        assertPostAfterBadRequest(true);
    }

    private static void assertPostAfterBadRequest(boolean legacyBackend) throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig());
                Socket firstClient = f.client(); Socket nextClient = f.client()) {
            String post = "POST " + f.serverConfig.getRootPath() + "/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n";
            send(firstClient, post);
            ChannelHandlerContext firstBackend = f.request();
            if (legacyBackend) {
                // Older WiLabs backends close non-200 responses without advertising it.
                var error = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.BAD_REQUEST);
                HttpUtil.setContentLength(error, 0);
                firstBackend.writeAndFlush(error).addListener(ChannelFutureListener.CLOSE).syncUninterruptibly();
            } else {
                new HttpServerResponse(firstBackend, HttpVersion.HTTP_1_1, HttpResponseStatus.BAD_REQUEST, true)
                        .end().syncUninterruptibly();
            }
            assertTrue(headers(firstClient).startsWith("HTTP/1.1 400"));
            firstBackend.channel().closeFuture().syncUninterruptibly();
            await(() -> f.pool.totalIdleSockets() == 1 || f.pool.totalConnections() == 0);

            AtomicInteger receivedPosts = new AtomicInteger();
            CompletableFuture<Void> responder = CompletableFuture.runAsync(() -> {
                try {
                    ChannelHandlerContext nextBackend = f.requests.poll(2, TimeUnit.SECONDS);
                    if (nextBackend != null) {
                        receivedPosts.incrementAndGet();
                        new HttpServerResponse(nextBackend, HttpVersion.HTTP_1_1, HttpResponseStatus.OK, true).end();
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw new CompletionException(interrupted);
                }
            });
            send(nextClient, post);
            String response = headers(nextClient);
            responder.get(4, TimeUnit.SECONDS);
            assertTrue(response.startsWith("HTTP/1.1 200"), response);
            assertEquals(1, receivedPosts.get(), "POST must reach the backend once without replay");
            assertEquals(2, f.connections.get(), "the closed upstream must be replaced");
            assertTrue(f.requests.isEmpty());
        }
    }

    private static HttpRequest request(String method) {
        return new HttpRequest(HttpVersion.HTTP_1_1, HttpMethod.valueOf(method), "/api/test", true);
    }
    private static void head(ChannelHandlerContext backend, int length) {
        DefaultHttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
        HttpUtil.setContentLength(response, length); backend.writeAndFlush(response);
    }
    private static DefaultHttpContent chunk(String value) {
        return new DefaultHttpContent(Unpooled.copiedBuffer(value, StandardCharsets.UTF_8));
    }
    private static DefaultLastHttpContent last(String value) {
        return new DefaultLastHttpContent(Unpooled.copiedBuffer(value, StandardCharsets.UTF_8));
    }

    @Test void disconnectDuringUploadReleasesEveryRetainedFrameOnce() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            f.server.requestHandler((req, channel, handler) -> {});
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            DefaultHttpContent body = chunk("partial upload");
            channel.writeInbound(request("POST"), body);
            assertEquals(1, body.refCnt());
            channel.close(); channel.close(); channel.checkException();
            assertEquals(0, body.refCnt());
            channel.finishAndReleaseAll();
        }
    }

    @Test void totalDeadlineCoversRoutingAndIgnoresLateRouteCallback() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setRequestTimeout(20))) {
            AtomicReference<Handler<AsyncResult<HttpEndpoint>>> route = new AtomicReference<>();
            AtomicReference<HttpRequest> routedRequest = new AtomicReference<>();
            f.server.requestHandler((req, channel, handler) -> { routedRequest.set(req); route.set(handler); });
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            DefaultLastHttpContent body = last("body");
            channel.writeInbound(request("POST"), body);
            channel.advanceTimeBy(21, TimeUnit.MILLISECONDS); channel.runScheduledPendingTasks();
            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.GATEWAY_TIMEOUT, response.status()); response.release();
            assertEquals(0, body.refCnt()); assertFalse(channel.isActive());
            AtomicInteger released = new AtomicInteger();
            assertFalse(routedRequest.get().attachRouteReservation(released::incrementAndGet));
            assertEquals(1, released.get(), "late selection must release its reservation immediately");
            route.get().handle(Future.succeededFuture(f.endpoint)); channel.runPendingTasks();
            assertEquals(0, f.pool.totalConnections());
            channel.finishAndReleaseAll();
        }
    }

    @Test void totalDeadlineCoversIncompleteUpload() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setRequestTimeout(20))) {
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            DefaultHttpContent body = chunk("partial");
            channel.writeInbound(request("POST"), body);
            channel.advanceTimeBy(21, TimeUnit.MILLISECONDS); channel.runScheduledPendingTasks();
            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.GATEWAY_TIMEOUT, response.status()); response.release();
            assertEquals(0, body.refCnt()); assertEquals(0, f.pool.totalConnections());
            channel.finishAndReleaseAll();
        }
    }

    @Test void disconnectCancelsQueuedAcquireWithoutForwardingOrDoubleRelease() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1))) {
            HttpMessageSocket<HttpServerResponse> held = result(f.pool.acquire(f.endpoint));
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            DefaultLastHttpContent body = last("cancel me");
            channel.writeInbound(request("POST"), body);
            await(() -> f.pool.endpointSnapshots().getFirst().waiters == 1);
            assertEquals(1, f.pool.activeRequests(f.endpoint));
            channel.close();
            await(() -> f.pool.endpointSnapshots().getFirst().waiters == 0);
            assertEquals(0, f.pool.activeRequests(f.endpoint));
            assertEquals(1, f.pool.endpointSnapshots().getFirst().queueWaits);
            f.pool.release(f.endpoint, held);
            await(() -> f.pool.totalIdleSockets() == 1);
            channel.runPendingTasks(); channel.checkException();
            assertEquals(0, body.refCnt()); assertTrue(f.requests.isEmpty());
            channel.finishAndReleaseAll();
        }
    }

    @Test void acquireTimeoutReleasesBodyAndProducesOneError() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()
                .setMaxConnectionsPerEndpoint(1).setAcquireTimeout(80))) {
            HttpMessageSocket<HttpServerResponse> held = result(f.pool.acquire(f.endpoint));
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            DefaultLastHttpContent body = last("timeout");
            channel.writeInbound(request("POST"), body);
            await(() -> { channel.runPendingTasks(); return !channel.isActive(); });
            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.GATEWAY_TIMEOUT, response.status()); response.release();
            assertNull(channel.readOutbound()); assertEquals(0, body.refCnt()); channel.checkException();
            assertEquals(0, f.pool.activeRequests(f.endpoint));
            assertEquals(1, f.pool.endpointSnapshots().getFirst().finishedAssignments);
            f.pool.invalidate(held); channel.finishAndReleaseAll();
        }
    }

    @Test void streamsBeforeBodyEndsAndReusesSocketForNextRequest() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()); Socket client = f.client()) {
            AtomicInteger released = new AtomicInteger();
            f.server.requestHandler((req, channel, handler) -> {
                assertTrue(req.attachRouteReservation(released::incrementAndGet));
                handler.handle(Future.succeededFuture(f.endpoint));
            });
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n\r\n");
            ChannelHandlerContext backend = f.request();
            head(backend, 10); backend.writeAndFlush(chunk("hello"));
            assertTrue(headers(client).startsWith("HTTP/1.1 200"));
            assertEquals("hello", new String(client.getInputStream().readNBytes(5), StandardCharsets.UTF_8));
            assertEquals(0, released.get(), "partial stream must still hold the route reservation");
            // The client has already received data, before LastHttpContent exists.
            backend.writeAndFlush(last("world"));
            assertEquals("world", new String(client.getInputStream().readNBytes(5), StandardCharsets.UTF_8));
            await(() -> f.pool.totalIdleSockets() == 1);
            assertEquals(1, released.get());
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
            ChannelHandlerContext second = f.request(); assertSame(backend.channel(), second.channel());
            head(second, 2); second.writeAndFlush(last("ok"));
            assertTrue(headers(client).toLowerCase(Locale.ROOT).contains("connection: close"));
            assertEquals("ok", new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(1, f.connections.get());
            await(() -> released.get() == 2);
        }
    }

    @Test void sequentialPostOnKeepAliveWhileThePreviousUpstreamReadCompletes() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1));
                Socket client = f.client(); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var upstream = result(f.pool.acquire(f.endpoint));
            var withheld = new CompletableFuture<ChannelHandlerContext>();
            upstream.eventLoop().submit(() -> {
                var pipeline = upstream.pipeline();
                var legacy = pipeline.context(com.approok.web.http.client.HttpClientHandlerAdapter.class);
                pipeline.addBefore(legacy.name(), "holdFinalReadComplete", new ChannelInboundHandlerAdapter() {
                    private boolean finalContent;

                    @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
                        finalContent |= msg instanceof LastHttpContent;
                        ctx.fireChannelRead(msg);
                    }

                    @Override public void channelReadComplete(ChannelHandlerContext ctx) {
                        if (!finalContent || !withheld.complete(ctx)) ctx.fireChannelReadComplete();
                    }
                });
            }).sync();
            f.pool.release(f.endpoint, upstream);
            await(() -> f.pool.totalIdleSockets() == 1);

            send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\n\r\nfirst");
            var first = f.request();
            assertEquals("first", f.requestBodies.remove());
            head(first, 12);
            first.writeAndFlush(last("first result")).sync();
            assertTrue(headers(client).startsWith("HTTP/1.1 200"));
            assertEquals("first result", new String(client.getInputStream().readNBytes(12), StandardCharsets.UTF_8));
            var previousRead = withheld.get(3, TimeUnit.SECONDS);

            var handled = workers.submit(() -> {
                var second = f.requests.poll(3, TimeUnit.SECONDS);
                if (second == null) return null;
                String body = f.requestBodies.remove();
                // Deliver the previous read's callback while the new exchange owns the downstream connection.
                previousRead.executor().submit(previousRead::fireChannelReadComplete).sync();
                head(second, 13);
                second.writeAndFlush(last("second result")).sync();
                return body;
            });

            send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                    + "Content-Length: 6\r\n\r\nsecond");
            String secondHeaders = headers(client);
            assertTrue(secondHeaders.startsWith("HTTP/1.1 200"),
                    () -> secondHeaders.isEmpty() ? "Gateway closed without sending headers for the second POST" : secondHeaders);
            assertEquals("second result", new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            assertEquals("second", handled.get(4, TimeUnit.SECONDS));
            await(() -> f.pool.totalIdleSockets() == 1);
            assertTrue(f.requests.isEmpty(), "the second POST must not be replayed");
            assertTrue(f.requestBodies.isEmpty());
        }
    }

    @Test void rejectsAnotherRequestWhileThePreviousResponseIsUnfinished() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()); Socket client = f.client()) {
            send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n");
            f.request();
            send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n");
            assertTrue(headers(client).startsWith("HTTP/1.1 400"));
            assertEquals("Bad Request", new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            await(() -> f.pool.totalConnections() == 0);
            assertTrue(f.requests.isEmpty(), "the overlapping POST must not reach the backend");
        }
    }

    @Test void upstreamCloseAfterHeadersClosesIncompleteResponseWithoutAppendingError() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()); Socket client = f.client()) {
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n\r\n");
            ChannelHandlerContext backend = f.request();
            head(backend, 100); backend.writeAndFlush(chunk("partial")).sync(); backend.close().sync();
            assertTrue(headers(client).startsWith("HTTP/1.1 200"));
            assertEquals("partial", new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            await(() -> f.pool.totalConnections() == 0);
            assertTrue(f.requests.isEmpty(), "response already committed; must not retry");
        }
    }

    @Test void bodyIdleTimeoutClosesStalledResponseAndInvalidatesSocket() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setResponseBodyTimeout(100));
                Socket client = f.client()) {
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n\r\n");
            head(f.request(), 100);
            assertTrue(headers(client).startsWith("HTTP/1.1 200"));
            assertEquals(-1, client.getInputStream().read());
            await(() -> f.pool.totalConnections() == 0);
        }
    }

    @Test void responseStartTimeoutReturns504AndClosesBackend() throws Exception {
        HttpClientConfig config = new HttpClientConfig(); config.setResponseTimeout(100);
        try (ProxyTestSupport f = new ProxyTestSupport(config); Socket client = f.client()) {
            send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1\r\n\r\nx");
            f.request();
            assertTrue(headers(client).startsWith("HTTP/1.1 504"));
            client.getInputStream().readAllBytes();
            await(() -> f.pool.totalConnections() == 0);
            assertTrue(f.requests.isEmpty(), "POST must not be replayed");
        }
    }

    @Test void totalDeadlineStillAppliesWhenBodyKeepsArriving() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()
                .setRequestTimeout(500).setResponseBodyTimeout(250)); Socket client = f.client()) {
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n\r\n");
            ChannelHandlerContext backend = f.request(); head(backend, 1000);
            io.netty.util.concurrent.ScheduledFuture<?> drip = backend.executor().scheduleAtFixedRate(
                    () -> backend.writeAndFlush(chunk("x")), 0, 30, TimeUnit.MILLISECONDS);
            try {
                assertTrue(headers(client).startsWith("HTTP/1.1 200"));
                int count = client.getInputStream().readAllBytes().length;
                assertTrue(count > 1 && count < 1000);
                await(() -> f.pool.totalConnections() == 0);
            } finally { drip.cancel(false); }
        }
    }

    @Test void slowDownstreamStopsFurtherUpstreamReadsUntilWritesComplete() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            HttpMessageSocket<HttpServerResponse> upstream = result(f.pool.acquire(f.endpoint));
            AtomicInteger reads = new AtomicInteger();
            upstream.eventLoop().submit(() -> upstream.pipeline().addFirst("readCounter", new ChannelOutboundHandlerAdapter() {
                @Override public void read(ChannelHandlerContext ctx) { reads.incrementAndGet(); ctx.read(); }
            })).sync();
            f.pool.release(f.endpoint, upstream); await(() -> f.pool.totalIdleSockets() == 1);
            List<Runnable> blocked = new ArrayList<>(); AtomicBoolean block = new AtomicBoolean(true);
            EmbeddedChannel channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
                @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                    if (block.get()) blocked.add(() -> ctx.writeAndFlush(msg, promise));
                    else ctx.write(msg, promise);
                }
            }, f.adapter());
            try {
                channel.writeInbound(request("GET"), LastHttpContent.EMPTY_LAST_CONTENT);
                await(() -> { channel.runPendingTasks(); return !f.requests.isEmpty(); });
                ChannelHandlerContext backend = f.request(); head(backend, 6); backend.writeAndFlush(chunk("one")).sync();
                await(() -> { channel.runPendingTasks(); return !blocked.isEmpty(); });
                backend.writeAndFlush(last("two")).sync();
                // Drain all queued source callbacks while its writes remain unresolved.
                for (int i = 0; i < 20; i++) { channel.runPendingTasks(); Thread.sleep(5); }
                assertEquals(1, reads.get(), "read-ahead must stop while downstream writes are pending");
                block.set(false); for (Runnable write : List.copyOf(blocked)) write.run(); blocked.clear();
                await(() -> { channel.runPendingTasks(); return f.pool.totalIdleSockets() == 1; });
                StringBuilder body = new StringBuilder(); Object output;
                while ((output = channel.readOutbound()) != null) {
                    if (output instanceof HttpContent content) body.append(content.content().toString(StandardCharsets.UTF_8));
                    ReferenceCountUtil.release(output);
                }
                assertEquals("onetwo", body.toString());
            } finally {
                block.set(false); for (Runnable write : blocked) write.run();
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test void disconnectAfterResponseHeadersInvalidatesStreamingSocket() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            Socket client = f.client();
            try {
                send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n\r\n");
                head(f.request(), 100); assertTrue(headers(client).startsWith("HTTP/1.1 200"));
            } finally { client.close(); }
            // AUTO_READ is paused for HTTP pipelining, but a TCP close must still be observed.
            await(() -> f.pool.totalConnections() == 0);
        }
    }

    @Test void refusedConnectionAndFailedRerouteReleaseBodyExactlyOnce() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            int port;
            try (java.net.ServerSocket unused = new java.net.ServerSocket(0)) { port = unused.getLocalPort(); }
            HttpEndpoint unavailable = new HttpEndpoint(HttpScheme.HTTP, "127.0.0.1", port);
            f.server.requestHandler((req, channel, handler) -> handler.handle(Future.succeededFuture(unavailable)));
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            DefaultLastHttpContent body = last("body");
            channel.writeInbound(request("POST"), body);
            await(() -> { channel.runPendingTasks(); return !channel.isActive(); });
            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.SERVICE_UNAVAILABLE, response.status()); response.release();
            assertNull(channel.readOutbound()); assertEquals(0, body.refCnt());
            channel.checkException(); await(() -> f.pool.totalConnections() == 0);
            channel.finishAndReleaseAll();
        }
    }

    @Test void safeRequestRetriesOnceBeforeHeadersAndKeepsRequestBodyIntact() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()); Socket client = f.client()) {
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 4\r\nConnection: close\r\n\r\ndata");
            ChannelHandlerContext first = f.request(); first.close().sync();
            ChannelHandlerContext retry = f.request();
            assertNotSame(first.channel(), retry.channel());
            assertEquals("data", f.requestBodies.take()); assertEquals("data", f.requestBodies.take());
            head(retry, 2); retry.writeAndFlush(last("ok"));
            assertTrue(headers(client).startsWith("HTTP/1.1 200"));
            assertEquals("ok", new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(2, f.connections.get());
        }
    }

    @Test void safeRequestResponseTimeoutRetriesOnlyOnce() throws Exception {
        HttpClientConfig config = new HttpClientConfig(); config.setResponseTimeout(150);
        try (ProxyTestSupport f = new ProxyTestSupport(config); Socket client = f.client()) {
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\n\r\n");
            f.request(); f.request();
            assertTrue(headers(client).startsWith("HTTP/1.1 504"));
            client.getInputStream().readAllBytes();
            await(() -> f.pool.totalConnections() == 0);
            assertTrue(f.requests.isEmpty()); assertEquals(2, f.connections.get());
        }
    }

    @Test void requestBodyLimitAcceptsAnOptionalEnvironmentValue() {
        assertEquals(8L * 1024 * 1024, Json.decodeValue("{}", GatewayConfig.class).getMaxRequestBodyBytes());
        assertEquals(8L * 1024 * 1024, Json.decodeValue("{\"maxRequestBodyBytes\":null}", GatewayConfig.class).getMaxRequestBodyBytes());
        assertEquals(64L * 1024 * 1024, Json.decodeValue("{\"maxRequestBodyBytes\":\"67108864\"}", GatewayConfig.class).getMaxRequestBodyBytes());
        assertThrows(JsonDecodeException.class, () -> Json.decodeValue("{\"maxRequestBodyBytes\":0}", GatewayConfig.class));
    }

    @Test void configuredBodyLimitCountsAllChunksAndAcceptsTheExactLimit() throws Exception {
        GatewayConfig config = Json.decodeValue("{\"maxRequestBodyBytes\":5}", GatewayConfig.class);
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            f.adapterFactory = () -> new HttpProxySourceHandlerAdapter(f.server, f.serverConfig, config, f.pool);
            try (Socket client = f.client()) {
                send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n"
                        + "2\r\nab\r\n3\r\ncde\r\n0\r\n\r\n");
                ChannelHandlerContext backend = f.request();
                assertEquals("abcde", f.requestBodies.poll());
                head(backend, 0);
                backend.writeAndFlush(LastHttpContent.EMPTY_LAST_CONTENT);
                assertTrue(headers(client).startsWith("HTTP/1.1 200"));
            }
            try (Socket client = f.client()) {
                send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n"
                        + "2\r\nab\r\n4\r\ncdef\r\n0\r\n\r\n");
                assertTrue(headers(client).startsWith("HTTP/1.1 413"));
                assertTrue(f.requests.isEmpty());
            }
        }
    }

    @Test void defaultFrameLimitStillBoundsHighlyFragmentedUploads() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            channel.writeInbound(request("POST"));
            for (int i = 1; i < 2048; i++) {
                channel.writeInbound(chunk("x"));
            }
            assertTrue(channel.isActive());
            channel.writeInbound(chunk("x"));
            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, response.status());
            response.release();
            assertEquals(0, f.pool.totalConnections());
            channel.finishAndReleaseAll();
        }
    }

    @Test void oversizedUploadReleasesAllFramesAndNeverAcquiresBackend() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            EmbeddedChannel channel = new EmbeddedChannel(f.adapter());
            DefaultHttpContent oversized = new DefaultHttpContent(Unpooled.buffer(8 * 1024 * 1024 + 1)
                    .writeZero(8 * 1024 * 1024 + 1));
            channel.writeInbound(request("POST"), oversized);
            FullHttpResponse response = channel.readOutbound();
            assertEquals(HttpResponseStatus.REQUEST_ENTITY_TOO_LARGE, response.status()); response.release();
            assertEquals(0, oversized.refCnt()); assertEquals(0, f.pool.totalConnections());
            channel.checkException(); channel.finishAndReleaseAll();
        }
    }

    @Test void chunkedResponsePreservesTrailersAndTerminatesCorrectly() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()); Socket client = f.client()) {
            send(client, "GET /api/test HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n");
            ChannelHandlerContext backend = f.request();
            DefaultHttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
            HttpUtil.setTransferEncodingChunked(response, true); backend.writeAndFlush(response);
            backend.writeAndFlush(chunk("hello"));
            DefaultLastHttpContent tail = last(""); tail.trailingHeaders().set("X-Checksum", "test");
            backend.writeAndFlush(tail);
            assertTrue(headers(client).toLowerCase(Locale.ROOT).contains("transfer-encoding: chunked"));
            String wireBody = new String(client.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
            assertTrue(wireBody.startsWith("5\r\nhello\r\n0\r\n"));
            assertTrue(wireBody.toLowerCase(Locale.ROOT).contains("x-checksum: test\r\n\r\n"));
        }
    }

    @Test void http10UnknownLengthResponseUsesCloseDelimitedStreaming() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig()); Socket client = f.client()) {
            send(client, "GET /api/test HTTP/1.0\r\nHost: localhost\r\nConnection: keep-alive\r\n\r\n");
            ChannelHandlerContext backend = f.request();
            DefaultHttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
            HttpUtil.setTransferEncodingChunked(response, true); backend.writeAndFlush(response);
            backend.writeAndFlush(last("hello"));
            String headers = headers(client).toLowerCase(Locale.ROOT);
            assertTrue(headers.startsWith("http/1.0 200")); assertFalse(headers.contains("transfer-encoding"));
            assertEquals("hello", new String(client.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    @Test void acquisitionDeliveredAfterClientCloseIsInvalidatedWithoutWriting() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            CountDownLatch waiting = new CountDownLatch(1), closeBeforeDelivery = new CountDownLatch(1);
            AtomicReference<HttpContent> body = new AtomicReference<>();
            f.adapterFactory = () -> new HttpProxySourceHandlerAdapter(f.server, f.serverConfig,
                    com.approok.web.config.GatewayConfig.getDefault(), f.pool) {
                @Override public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    super.channelRead(ctx, msg);
                    if (msg instanceof LastHttpContent content) {
                        body.set(content); waiting.countDown();
                        // Hold the real source event loop while the pool delivers its result.
                        try { closeBeforeDelivery.await(3, TimeUnit.SECONDS); }
                        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                        ctx.close();
                    }
                }
            };
            try (Socket client = f.client()) {
                send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 4\r\n\r\ndata");
                assertTrue(waiting.await(3, TimeUnit.SECONDS));
                await(() -> f.pool.totalConnections() == 1 && f.pool.totalPendingConnects() == 0);
                closeBeforeDelivery.countDown();
                await(() -> f.pool.totalConnections() == 0);
                assertTrue(f.requests.isEmpty()); assertEquals(0, body.get().refCnt());
            } finally { closeBeforeDelivery.countDown(); }
        }
    }

    @Test void failedDownstreamWriteReleasesChunkAndClosesUpstream() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            List<HttpContent> failedWrites = new ArrayList<>();
            EmbeddedChannel channel = new EmbeddedChannel(new ChannelOutboundHandlerAdapter() {
                @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                    if (msg instanceof HttpContent content) {
                        failedWrites.add(content); ReferenceCountUtil.release(msg);
                        promise.setFailure(new java.io.IOException("client write failed"));
                    } else ctx.write(msg, promise);
                }
            }, f.adapter());
            channel.writeInbound(request("GET"), LastHttpContent.EMPTY_LAST_CONTENT);
            await(() -> { channel.runPendingTasks(); return !f.requests.isEmpty(); });
            ChannelHandlerContext backend = f.request(); head(backend, 5); backend.writeAndFlush(last("hello"));
            await(() -> { channel.runPendingTasks(); return !channel.isActive(); });
            await(() -> f.pool.totalConnections() == 0);
            assertFalse(failedWrites.isEmpty()); assertTrue(failedWrites.stream().allMatch(c -> c.refCnt() == 0));
            channel.checkException(); channel.finishAndReleaseAll();
        }
    }
}
