package com.approok.web.http.client;

import com.approok.core.async.Promise;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServerResponse;
import io.netty.channel.ChannelHandlerContext;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class HttpClientConnectStateTest {
    @Test void channelActiveAndBootstrapCompletionCanArriveInEitherOrder() throws Exception {
        for (boolean bootstrapFirst : new boolean[] {false, true}) {
            HttpMessageSocket<HttpServerResponse> socket = new HttpMessageSocket<>();
            try {
                Promise<HttpMessageSocket<HttpServerResponse>> promise = Promise.promise();
                AtomicInteger callbacks = new AtomicInteger();
                promise.onComplete(ar -> callbacks.incrementAndGet());
                HttpClientHandlerAdapter handler = new HttpClientHandlerAdapter(promise, socket);
                ChannelHandlerContext context = context(socket);
                if (bootstrapFirst) assertTrue(promise.tryComplete(socket));
                assertDoesNotThrow(() -> handler.channelActive(context));
                assertFalse(promise.tryComplete(socket));
                assertDoesNotThrow(() -> handler.channelActive(context));
                assertTrue(promise.succeeded());
                assertFalse(promise.failed());
                assertNull(promise.cause());
                assertSame(socket, promise.result());
                assertEquals(1, callbacks.get());
            } finally {
                socket.unsafe().closeForcibly();
            }
        }
    }

    @Test void lateChannelActiveCannotReplaceAnEarlierFailure() {
        HttpMessageSocket<HttpServerResponse> socket = new HttpMessageSocket<>();
        try {
            Promise<HttpMessageSocket<HttpServerResponse>> promise = Promise.promise();
            Throwable failure = new IllegalStateException("connection failed");
            promise.fail(failure);
            HttpClientHandlerAdapter handler = new HttpClientHandlerAdapter(promise, socket);
            assertDoesNotThrow(() -> handler.channelActive(context(socket)));
            assertFalse(promise.succeeded());
            assertTrue(promise.isFailed());
            assertSame(failure, promise.cause());
            assertNull(promise.result());
        } finally {
            socket.unsafe().closeForcibly();
        }
    }

    @Test void legacyAdapterAlsoToleratesBootstrapAndLateChannelActive() {
        for (boolean failed : new boolean[] {false, true}) {
            HttpMessageSocket<HttpServerResponse> socket = new HttpMessageSocket<>();
            try {
                Promise<HttpMessageSocket<HttpServerResponse>> promise = Promise.promise();
                Throwable error = new IllegalStateException("connect failed");
                if (failed) promise.fail(error); else promise.complete(socket);
                com.approok.web.http.HttpClientHandlerAdapter handler =
                        new com.approok.web.http.HttpClientHandlerAdapter(promise, socket);
                assertDoesNotThrow(() -> handler.channelActive(context(socket)));
                assertDoesNotThrow(() -> handler.channelActive(context(socket)));
                assertEquals(failed, promise.failed());
                assertSame(failed ? error : null, promise.cause());
                assertSame(failed ? null : socket, promise.result());
            } finally { socket.unsafe().closeForcibly(); }
        }
    }

    private static ChannelHandlerContext context(HttpMessageSocket<?> socket) {
        return (ChannelHandlerContext) Proxy.newProxyInstance(ChannelHandlerContext.class.getClassLoader(),
                new Class<?>[] {ChannelHandlerContext.class}, (proxy, method, arguments) -> {
                    if (method.getName().equals("channel")) return socket;
                    if (method.getName().equals("fireChannelActive")) return proxy;
                    throw new UnsupportedOperationException(method.getName());
                });
    }
}
