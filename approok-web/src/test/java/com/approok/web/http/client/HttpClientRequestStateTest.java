package com.approok.web.http.client;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.buffer.Buffer;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServerResponse;
import com.approok.web.http.discoveryV2.HttpClientResponseTimeoutException;
import io.netty.channel.ChannelFuture;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class HttpClientRequestStateTest {
    private static class Exchange implements AutoCloseable {
        final EmbeddedChannel scheduler = new EmbeddedChannel();
        final AtomicInteger closes = new AtomicInteger();
        final HttpMessageSocket<HttpServerResponse> socket = new HttpMessageSocket<>() {
            @Override public ChannelFuture writeAndFlush(Object message) { return newSucceededFuture(); }
            @Override public ChannelFuture close() { closes.incrementAndGet(); return newSucceededFuture(); }
        };
        final Buffer body = Buffer.buffer();
        final Promise<HttpServerResponse> result;
        final AtomicInteger completions = new AtomicInteger();
        Exchange() {
            HttpClientConfig config = new HttpClientConfig();
            config.setResponseTimeout(100);
            HttpClient client = new HttpClient(null, config, scheduler.eventLoop()) {
                @Override public Future<HttpMessageSocket<HttpServerResponse>> connect() {
                    return Future.succeededFuture(socket);
                }
            };
            result = client.get(80, "localhost", "/test").go(body);
            result.onComplete(ar -> completions.incrementAndGet());
        }
        HttpServerResponse response() {
            return new HttpServerResponse(null, HttpVersion.HTTP_1_1, HttpResponseStatus.OK, false);
        }
        void timeout() {
            scheduler.advanceTimeBy(101, TimeUnit.MILLISECONDS);
            scheduler.runScheduledPendingTasks();
        }
        public void close() {
            scheduler.finishAndReleaseAll();
            socket.unsafe().closeForcibly();
            body.release();
        }
    }

    @Test void requestsUseTheAppRookUserAgentByDefault() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            HttpClient client = new HttpClient(null, new HttpClientConfig(), channel.eventLoop());
            var request = client.get(80, "localhost", "/");
            assertEquals("AppRook/HttpClient", request.headers().get(HttpHeaderNames.USER_AGENT));
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test void successRemainsSuccessfulAfterLateSocketFailureAndTimeout() {
        try (Exchange exchange = new Exchange()) {
            assertFalse(exchange.result.succeeded());
            assertFalse(exchange.result.failed());
            assertNull(exchange.result.cause());
            HttpServerResponse response = exchange.response();
            exchange.socket.handler().handle(response);
            assertDoesNotThrow(() -> exchange.socket.exceptionCaught().handle(new Exception("late failure")));
            exchange.timeout();
            assertTrue(exchange.result.succeeded());
            assertFalse(exchange.result.isFailed());
            assertNull(exchange.result.cause());
            assertSame(response, exchange.result.result());
            assertEquals(1, exchange.completions.get());
            assertEquals(0, exchange.closes.get(), "Successful response cancels its timer");
        }
    }

    @Test void timeoutWinsOverALateResponseAndSocketFailure() {
        try (Exchange exchange = new Exchange()) {
            exchange.timeout();
            assertTrue(exchange.result.failed());
            Throwable failure = exchange.result.cause();
            assertTrue(failure instanceof HttpClientResponseTimeoutException);
            assertDoesNotThrow(() -> exchange.socket.handler().handle(exchange.response()));
            assertDoesNotThrow(() -> exchange.socket.exceptionCaught().handle(new Exception("late failure")));
            assertFalse(exchange.result.succeeded());
            assertTrue(exchange.result.isFailed());
            assertSame(failure, exchange.result.cause());
            assertNull(exchange.result.result());
            assertEquals(1, exchange.completions.get());
            assertEquals(1, exchange.closes.get());
        }
    }
}
