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

    @Test void snapshotCountsAndDurationsDescribeTheSameFinishedAssignments() throws Exception {
        try (var f = new ProxyTestSupport(new HttpClientConfig()); var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            int count = 20000;
            var assignments = new ArrayList<HttpProxyClientPool.EndpointAssignment>(count);
            for (int i = 0; i < count; i++) assignments.add(f.pool.beginAssignment(f.endpoint, null));
            var start = new CountDownLatch(1);
            List<Future<?>> writers = new ArrayList<>();
            for (int group = 0; group < 4; group++) {
                var batch = assignments.subList(group * count / 4, (group + 1) * count / 4);
                writers.add(workers.submit(() -> {
                    start.await();
                    batch.forEach(HttpProxyClientPool.EndpointAssignment::close);
                    return null;
                }));
            }
            start.countDown();
            var previous = f.pool.endpointSnapshots().getFirst();
            for (int i = 0; i < count; i++) {
                var current = f.pool.endpointSnapshots().getFirst();
                assertEquals(count, current.activeRequests + current.finishedAssignments);
                if (previous.finishedAssignments == current.finishedAssignments) {
                    assertEquals(previous.assignmentNanos, current.assignmentNanos);
                }
                previous = current;
                if (current.activeRequests == 0) break;
            }
            for (var writer : writers) writer.get(5, TimeUnit.SECONDS);
            assertEquals(count, f.pool.endpointSnapshots().getFirst().finishedAssignments);
        }
    }

    @Test void retiredEndpointDrainsAndRejoinRetainsItsLiveMeasurement() throws Exception {
        try (var f = new ProxyTestSupport(new HttpClientConfig().setIdleSocketTimeout(0))) {
            var owned = new AtomicBoolean(true);
            java.util.function.Predicate<HttpEndpoint> catalog = ignored -> owned.get();
            var held = f.pool.beginAssignment(f.endpoint, catalog);
            var socket = result(f.pool.acquire(f.endpoint));
            owned.set(false);
            f.pool.retireEndpoint(f.endpoint);
            held.close();
            assertEquals(1, f.pool.endpointSnapshots().getFirst().connections);
            owned.set(true);
            var next = f.pool.beginAssignment(f.endpoint, catalog);
            f.pool.release(f.endpoint, socket);
            await(() -> f.pool.totalIdleSockets() == 1);
            next.close();
            assertEquals(2, f.pool.endpointSnapshots().getFirst().finishedAssignments);
            owned.set(false);
            f.pool.retireEndpoint(f.endpoint);
            await(() -> f.pool.endpointSnapshots().isEmpty());
            // A previously reserved exchange may only reach its source event loop after retirement.
            var returning = f.pool.beginAssignment(f.endpoint, catalog);
            var uploading = f.pool.beginAssignment(f.endpoint, catalog);
            var lateSocket = result(f.pool.acquire(f.endpoint));
            returning.close();
            f.pool.release(f.endpoint, lateSocket);
            await(() -> f.pool.totalIdleSockets() == 1);
            uploading.close();
            await(() -> f.pool.endpointSnapshots().isEmpty());
        }
    }

    @Test void retiringCatalogAtSharedAddressPreservesIndependentConnection() throws Exception {
        try (var f = new ProxyTestSupport(new HttpClientConfig().setIdleSocketTimeout(0))) {
            var owned = new AtomicBoolean(true);
            var independent = f.pool.beginAssignment(f.endpoint, null);
            var socket = result(f.pool.acquire(f.endpoint));
            independent.close();
            f.pool.release(f.endpoint, socket);
            await(() -> f.pool.totalIdleSockets() == 1);
            // The first catalog never forwarded traffic at this address.
            f.pool.retireEndpoint(f.endpoint);
            assertSame(socket, result(f.pool.acquire(f.endpoint)));
            // A later catalog shares the address and then withdraws while a lease is out.
            var catalog = f.pool.beginAssignment(f.endpoint, ignored -> owned.get());
            owned.set(false);
            f.pool.retireEndpoint(f.endpoint);
            catalog.close();
            f.pool.release(f.endpoint, socket);
            await(() -> f.pool.totalIdleSockets() == 1);
            assertSame(socket, result(f.pool.acquire(f.endpoint)));
            assertEquals(2, f.pool.endpointSnapshots().getFirst().finishedAssignments);
        }
    }

    @Test void alternateAcquisitionUsesOnlyImmediateCapacity() throws Exception {
        try (var f = new ProxyTestSupport(new HttpClientConfig().setMaxConnectionsPerEndpoint(1))) {
            var held = result(f.pool.acquire(f.endpoint));
            var failure = assertThrows(ExecutionException.class,
                    () -> result(f.pool.acquireCancellable(f.endpoint, false).future()));
            assertTrue(assertInstanceOf(HttpProxyClientPool.PoolOverloadedException.class, failure.getCause()).isEndpointOnly());
            var snapshot = f.pool.endpointSnapshots().getFirst();
            assertEquals(0, snapshot.waiters);
            assertEquals(0, snapshot.queueWaits);
            f.pool.release(f.endpoint, held);
            await(() -> f.pool.totalIdleSockets() == 1);
            assertSame(held, result(f.pool.acquireCancellable(f.endpoint, false).future()));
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
