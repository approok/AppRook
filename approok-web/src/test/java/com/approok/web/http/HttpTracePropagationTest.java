package com.approok.web.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.socket.http.HttpServerDiagnostics;
import com.approok.core.telemetry.RuntimeTracer;
import com.approok.core.telemetry.TraceContext;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import org.junit.jupiter.api.Test;

class HttpTracePropagationTest {
    private static final String PARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-cafebabecafebabe-01";
    private static final String FIRST = "00-4bf92f3577b34da6a3ce929d0e0e4736-0123456789abcdef-01";
    private static final String SECOND = "00-11111111111111111111111111111111-2222222222222222-01";

    @Test
    void scopesTwoRequestsAndEndsTheAbandonedSpanOnDisconnect() {
        var config = AppRookConfig.defaultConfig();
        config.setWorkerThreadCount(1);
        config.setContextThreadCount(1);
        var runtime = new EventBusApplication("http-tracing-test", config);
        var completed = new ArrayList<Boolean>();
        var parents = new ArrayList<String>();
        var observed = new ArrayList<String>();
        runtime.tracer((kind, operation, parent) -> {
            parents.add(parent);
            String id = parents.size() == 1 ? FIRST : SECOND;
            return new RuntimeTracer.Span() {
                @Override public String traceparent() { return id; }
                @Override public void end(boolean failed) { completed.add(failed); }
            };
        });
        var listener = runtime.httpServerDiagnostics().register(HttpServerDiagnostics.Kind.APPLICATION,
                false, "/", null, "127.0.0.1", 0);
        var channel = new EmbeddedChannel(new HttpRequestMeter(listener, runtime, RuntimeTracer.Kind.HTTP_SERVER),
                new SimpleChannelInboundHandler<Object>() {
                    @Override protected void channelRead0(ChannelHandlerContext context, Object message) {
                        observed.add(TraceContext.current());
                    }
                });
        try {
            var first = request();
            channel.writeInbound(first, LastHttpContent.EMPTY_LAST_CONTENT);
            assertEquals(FIRST, first.getServerTraceparent());
            assertNull(TraceContext.current());
            channel.writeOutbound(new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK));

            var second = request();
            second.headers().add(TraceContext.HEADER, PARENT);
            channel.writeInbound(second);
            assertEquals(SECOND, second.getServerTraceparent());
            assertNull(TraceContext.current());
            channel.close().syncUninterruptibly();

            assertEquals(PARENT, parents.getFirst());
            assertNull(parents.getLast());
            assertEquals(List.of(FIRST, FIRST, SECOND), observed);
            assertEquals(List.of(false, true), completed);
        } finally {
            channel.finishAndReleaseAll();
            runtime.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            runtime.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    private static HttpRequest request() {
        var request = new HttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/", true);
        request.headers().set(TraceContext.HEADER, PARENT);
        return request;
    }
}
