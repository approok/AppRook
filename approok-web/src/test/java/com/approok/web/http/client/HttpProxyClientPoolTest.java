package com.approok.web.http.client;

import static org.junit.jupiter.api.Assertions.*;
import static com.approok.web.http.ProxyTestSupport.*;
import com.approok.web.http.*;
import com.approok.web.config.HttpClientConfig;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import io.netty.channel.*;
import io.netty.handler.codec.http.HttpScheme;

class HttpProxyClientPoolTest {
    @Test void concurrentAcquiresRespectEndpointLimitAndReuseReleasedLease() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(2))) {
            ExecutorService callers = Executors.newFixedThreadPool(8);
            List<HttpProxyClientPool.Acquisition> acquisitions = Collections.synchronizedList(new ArrayList<>());
            List<HttpMessageSocket<HttpServerResponse>> sockets = Collections.synchronizedList(new ArrayList<>());
            try {
                CountDownLatch start = new CountDownLatch(1);
                for (int i = 0; i < 24; i++) callers.submit(() -> {
                    try { start.await(); } catch (InterruptedException e) { throw new RuntimeException(e); }
                    HttpProxyClientPool.Acquisition acquisition = f.pool.acquireCancellable(f.endpoint);
                    acquisitions.add(acquisition); acquisition.future().onSuccess(sockets::add);
                });
                start.countDown();
                // Reservations can fill the endpoint before either connect callback delivers its socket.
                await(() -> acquisitions.size() == 24 && sockets.size() == 2
                        && f.pool.endpointSnapshots().getFirst().waiters == 22);
                assertEquals(2, f.pool.totalConnections()); assertEquals(2, sockets.size());
                HttpMessageSocket<HttpServerResponse> returned = sockets.getFirst();
                f.pool.release(f.endpoint, returned);
                await(() -> sockets.size() == 3);
                assertSame(returned, sockets.get(2)); assertEquals(2, f.pool.totalConnections());
                for (HttpProxyClientPool.Acquisition acquisition : acquisitions) acquisition.cancel();
                f.pool.closeAll(); await(() -> f.pool.totalConnections() == 0);
            } finally { callers.shutdownNow(); }
        }
    }

    @Test void globalCapIncludesIdleConnectionsAndAllowsAnotherEndpointToProgress() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxTotalConnections(1))) {
            HttpMessageSocket<HttpServerResponse> first = result(f.pool.acquire(f.endpoint));
            HttpEndpoint other = new HttpEndpoint(HttpScheme.HTTP, "localhost", f.endpoint.getPort());
            HttpProxyClientPool.Acquisition waiting = f.pool.acquireCancellable(other);
            AtomicReference<HttpMessageSocket<HttpServerResponse>> acquired = new AtomicReference<>();
            waiting.future().onSuccess(acquired::set);
            await(() -> f.pool.endpointSnapshots().stream().mapToInt(p -> p.waiters).sum() == 1);
            assertEquals(1, f.pool.totalConnections()); assertNull(acquired.get());
            f.pool.release(f.endpoint, first);
            await(() -> acquired.get() != null);
            assertFalse(first.isOpen()); assertEquals(1, f.pool.totalConnections());
            f.pool.invalidate(acquired.get()); await(() -> f.pool.totalConnections() == 0);
        }
    }

    @Test void queueOverflowFailsFastAndCancelledWaiterIsNeverDelivered() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1)
                .setMaxPendingAcquiresPerEndpoint(1).setMaxPendingAcquires(1))) {
            HttpMessageSocket<HttpServerResponse> held = result(f.pool.acquire(f.endpoint));
            HttpProxyClientPool.Acquisition queued = f.pool.acquireCancellable(f.endpoint);
            AtomicInteger delivered = new AtomicInteger(); AtomicReference<Throwable> cancellation = new AtomicReference<>();
            queued.future().onSuccess(s -> delivered.incrementAndGet()).onFailure(cancellation::set);
            await(() -> f.pool.endpointSnapshots().getFirst().waiters == 1);
            ExecutionException overflow = assertThrows(ExecutionException.class, () -> result(f.pool.acquire(f.endpoint)));
            assertInstanceOf(HttpProxyClientPool.PoolOverloadedException.class, overflow.getCause());
            queued.cancel(); await(() -> cancellation.get() != null);
            assertInstanceOf(CancellationException.class, cancellation.get());
            f.pool.release(f.endpoint, held); await(() -> f.pool.totalIdleSockets() == 1);
            assertEquals(0, delivered.get()); assertEquals(0, f.pool.endpointSnapshots().getFirst().waiters);
        }
    }

    @Test void queueDeadlineRemovesWaiterAndDoesNotConsumeNextReleasedSocket() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1).setAcquireTimeout(100))) {
            HttpMessageSocket<HttpServerResponse> held = result(f.pool.acquire(f.endpoint));
            ExecutionException timeout = assertThrows(ExecutionException.class, () -> result(f.pool.acquire(f.endpoint)));
            assertFalse(assertInstanceOf(HttpProxyClientPool.AcquisitionTimeoutException.class, timeout.getCause()).wasConnecting());
            assertEquals(0, f.pool.endpointSnapshots().getFirst().waiters);
            f.pool.release(f.endpoint, held); await(() -> f.pool.totalIdleSockets() == 1);
            assertSame(held, result(f.pool.acquire(f.endpoint)));
        }
    }

    @Test void closingPoolRejectsWaitersAndFutureAcquiresAndClosesLeases() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1))) {
            HttpMessageSocket<HttpServerResponse> held = result(f.pool.acquire(f.endpoint));
            HttpProxyClientPool.Acquisition pending = f.pool.acquireCancellable(f.endpoint);
            await(() -> f.pool.endpointSnapshots().getFirst().waiters == 1);
            f.pool.closeAll();
            assertThrows(ExecutionException.class, () -> result(pending.future()));
            assertThrows(ExecutionException.class, () -> result(f.pool.acquire(f.endpoint)));
            await(() -> f.pool.totalConnections() == 0); assertFalse(held.isOpen());
            f.pool.release(f.endpoint, held); assertEquals(0, f.pool.totalIdleSockets());
        }
    }

    @Test void duplicateReleaseCannotCreateDuplicateIdleEntry() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1))) {
            HttpMessageSocket<HttpServerResponse> socket = result(f.pool.acquire(f.endpoint));
            f.pool.release(f.endpoint, socket); f.pool.release(f.endpoint, socket);
            await(() -> f.pool.totalIdleSockets() == 1);
            assertSame(socket, result(f.pool.acquire(f.endpoint)));
            HttpProxyClientPool.Acquisition pending = f.pool.acquireCancellable(f.endpoint);
            await(() -> f.pool.endpointSnapshots().getFirst().waiters == 1);
            pending.cancel(); f.pool.invalidate(socket);
        }
    }

    @Test void endpointConfigurationPreservesTimeoutsHeadersAndLimits() {
        HttpClientConfig original = new HttpClientConfig().setMaxHeaderSize(3210).setMaxTotalConnections(7)
                .setMaxConnectionsPerEndpoint(3).setAcquireTimeout(150).setRequestTimeout(200).setResponseBodyTimeout(90)
                .setEndpointFailureThreshold(7).setEndpointRecoveryDelay(3500);
        original.setConnectTimeout(12345); original.setResponseTimeout(456);
        HttpClientConfig copy = new HttpClientConfig(original);
        assertEquals(12345, copy.getConnectTimeout()); assertEquals(456, copy.getResponseTimeout());
        assertEquals(3210, copy.getMaxHeaderSize()); assertEquals(7, copy.getMaxTotalConnections());
        assertEquals(3, copy.getMaxConnectionsPerEndpoint()); assertEquals(150, copy.getAcquireTimeout());
        assertEquals(200, copy.getRequestTimeout()); assertEquals(90, copy.getResponseBodyTimeout());
        assertEquals(7, copy.getEndpointFailureThreshold()); assertEquals(3500, copy.getEndpointRecoveryDelay());
    }

    @Test void connectingDeadlineReturns504AndOpensEndpointCircuit() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            List<ChannelPromise> connects = Collections.synchronizedList(new ArrayList<>());
            HttpProxyClientPool pool = new HttpProxyClientPool(f.context,
                    new HttpClientConfig().setAcquireTimeout(150).setEndpointFailureThreshold(1), f.group, 3, (endpoint, config) -> {
                        HttpMessageSocket<HttpServerResponse> socket = new HttpMessageSocket<>();
                        f.group.register(socket);
                        ChannelPromise promise = new DefaultChannelPromise(socket, f.group.next());
                        connects.add(promise); return promise;
                    });
            f.adapterFactory = () -> new com.approok.web.http.HttpProxySourceHandlerAdapter(f.server, f.serverConfig,
                    com.approok.web.config.GatewayConfig.getDefault(), pool);
            try (java.net.Socket client = f.client()) {
                send(client, "POST /api/test HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n\r\n");
                assertTrue(headers(client).startsWith("HTTP/1.1 504"));
                assertEquals(com.approok.web.http.HttpEndpointHealth.Status.OPEN, pool.health().snapshot(f.endpoint).status());
                await(() -> pool.totalConnections() == 0 && pool.totalPendingConnects() == 0);
                assertEquals(1, connects.size()); assertFalse(connects.getFirst().channel().isOpen());
            } finally { pool.closeAll(); }
        }
    }

    @Test void connectingReservationsAreAtomicAndCancellationClosesPendingChannels() throws Exception {
        try (ProxyTestSupport f = new ProxyTestSupport(new HttpClientConfig())) {
            List<ChannelPromise> connects = Collections.synchronizedList(new ArrayList<>());
            HttpProxyClientPool pool = new HttpProxyClientPool(f.context,
                    new HttpClientConfig().setMaxConnectionsPerEndpoint(20), f.group, 3, (endpoint, config) -> {
                        HttpMessageSocket<HttpServerResponse> socket = new HttpMessageSocket<>();
                        socket.config().setAutoRead(false);
                        f.group.register(socket);
                        ChannelPromise promise = new DefaultChannelPromise(socket, f.group.next());
                        connects.add(promise); return promise;
                    });
            try {
                List<HttpProxyClientPool.Acquisition> pending = new ArrayList<>();
                for (int i = 0; i < 30; i++) pending.add(pool.acquireCancellable(f.endpoint));
                await(() -> {
                    var snapshots = pool.endpointSnapshots();
                    return !snapshots.isEmpty() && snapshots.getFirst().waiters == 22;
                });
                assertEquals(8, connects.size()); assertEquals(8, pool.totalPendingConnects());
                assertEquals(8, pool.totalConnections());
                for (HttpProxyClientPool.Acquisition a : pending) a.cancel();
                await(() -> pool.totalPendingConnects() == 0 && pool.totalConnections() == 0);
                assertTrue(connects.stream().allMatch(p -> !p.channel().isOpen()));
                assertEquals(0, pool.endpointSnapshots().getFirst().waiters);
            } finally { pool.closeAll(); }
        }
    }
}
