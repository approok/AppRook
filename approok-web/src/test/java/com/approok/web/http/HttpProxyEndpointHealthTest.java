package com.approok.web.http;

import java.net.Socket;
import java.io.IOException;
import com.approok.web.config.HttpClientConfig;
import io.netty.channel.ConnectTimeoutException;
import io.netty.handler.codec.http.*;
import io.netty.handler.ssl.SslHandshakeTimeoutException;
import io.netty.handler.timeout.ReadTimeoutException;
import org.junit.jupiter.api.Test;
import static com.approok.web.http.ProxyTestSupport.*;
import static com.approok.web.http.HttpEndpointHealth.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class HttpProxyEndpointHealthTest {
    private static final String POST = "POST /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\nConnection: close\r\n\r\n";
    private static HttpClientConfig config() { return new HttpClientConfig().setEndpointFailureThreshold(1).setEndpointRecoveryDelay(60_000); }
    private static void healthy(ProxyTestSupport f) {
        assertEquals(CLOSED, f.pool.health().snapshot(f.endpoint).status());
        assertEquals(0, f.pool.health().snapshot(f.endpoint).consecutiveFailures());
    }

    @Test void responseTimeoutOpensCircuitAndLaterRequestsDoNotConnect() throws Exception {
        var config = config(); config.setResponseTimeout(150);
        try (var f = new ProxyTestSupport(config)) {
            try (Socket client = f.client()) {
                send(client, POST); f.request();
                assertTrue(headers(client).startsWith("HTTP/1.1 504"));
            }
            assertEquals(OPEN, f.pool.health().snapshot(f.endpoint).status());
            try (Socket client = f.client()) {
                send(client, POST); assertTrue(headers(client).startsWith("HTTP/1.1 503"));
            }
            assertEquals(1, f.connections.get()); assertTrue(f.requests.isEmpty());
            await(() -> f.pool.totalConnections() == 0);
        }
    }

    @Test void truncatedResponseAndMalformedResponseCountAsTransportFailures() throws Exception {
        try (var f = new ProxyTestSupport(config()); Socket client = f.client()) {
            send(client, POST); var backend = f.request();
            var head = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.OK);
            HttpUtil.setContentLength(head, 10); backend.writeAndFlush(head).sync();
            assertTrue(headers(client).startsWith("HTTP/1.1 200")); backend.close().sync();
            assertEquals(-1, client.getInputStream().read());
            assertEquals(OPEN, f.pool.health().snapshot(f.endpoint).status());
        }
        try (var f = new ProxyTestSupport(config()); Socket client = f.client()) {
            send(client, POST); var backend = f.request();
            backend.pipeline().context(HttpServerCodec.class).writeAndFlush(
                    io.netty.buffer.Unpooled.copiedBuffer("not-http\r\n\r\n", java.nio.charset.StandardCharsets.US_ASCII)).sync();
            assertTrue(headers(client).startsWith("HTTP/1.1 502"));
            assertEquals(OPEN, f.pool.health().snapshot(f.endpoint).status());
        }
    }

    @Test void applicationErrorIsStillACompletedTransportResponse() throws Exception {
        try (var f = new ProxyTestSupport(config()); Socket client = f.client()) {
            send(client, POST); var backend = f.request();
            var response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.INTERNAL_SERVER_ERROR);
            HttpUtil.setContentLength(response, 0); backend.writeAndFlush(response).sync();
            assertTrue(headers(client).startsWith("HTTP/1.1 500"));
            assertEquals(-1, client.getInputStream().read()); healthy(f);
        }
    }

    @Test void clientDisconnectAndTotalDeadlineDoNotBlameEndpoint() throws Exception {
        try (var f = new ProxyTestSupport(config())) {
            try (Socket client = f.client()) { send(client, POST); f.request(); }
            await(() -> f.pool.totalConnections() == 0); healthy(f);
        }
        try (var f = new ProxyTestSupport(config().setRequestTimeout(200)); Socket client = f.client()) {
            send(client, POST); f.request();
            assertTrue(headers(client).startsWith("HTTP/1.1 504")); healthy(f);
            await(() -> f.pool.totalConnections() == 0);
        }
    }

    @Test void localQueueTimeoutAndOverloadDoNotBlameEndpoint() throws Exception {
        try (var f = new ProxyTestSupport(config().setMaxConnectionsPerEndpoint(1)
                .setMaxPendingAcquiresPerEndpoint(1).setAcquireTimeout(500))) {
            var held = result(f.pool.acquire(f.endpoint));
            try (Socket queued = f.client(); Socket overflow = f.client()) {
                send(queued, POST); await(() -> f.pool.endpointSnapshots().getFirst().waiters == 1);
                send(overflow, POST); assertTrue(headers(overflow).startsWith("HTTP/1.1 503")); healthy(f);
                assertTrue(headers(queued).startsWith("HTTP/1.1 504")); healthy(f);
            }
            f.pool.release(f.endpoint, held); await(() -> f.pool.totalIdleSockets() == 1);
            assertTrue(f.requests.isEmpty());
        }
    }

    @Test void mapsWrappedNettyConnectReadAndTlsTimeoutsTo504() {
        for (Throwable timeout : new Throwable[] { new ConnectTimeoutException("connect"),
                ReadTimeoutException.INSTANCE, new SslHandshakeTimeoutException("handshake"),
                new java.util.concurrent.TimeoutException("acquire") }) {
            assertEquals(HttpResponseStatus.GATEWAY_TIMEOUT, HttpProxySourceHandlerAdapter.statusFor(new IOException(timeout)));
        }
        assertEquals(HttpResponseStatus.BAD_GATEWAY, HttpProxySourceHandlerAdapter.statusFor(new IOException("reset")));
    }
}
