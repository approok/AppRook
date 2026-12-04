package com.approok.web.http.client;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import com.approok.core.Context;
import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.socket.SocketAddress;
import com.approok.web.config.HttpClientConfig;
import com.approok.web.http.HttpEndpoint;
import com.approok.web.http.HttpEndpointHealth;
import com.approok.web.http.HttpMessageSocket;
import com.approok.web.http.HttpServerResponse;
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.handler.codec.http.HttpScheme;
import io.netty.util.concurrent.ScheduledFuture;

/**
 * Bounded, cancellable upstream pool. Reservations, waiters and ownership
 * transitions run on one event loop; network I/O uses the shared worker group.
 * Reservations include connecting, leased and idle sockets, until actual close.
 */
public final class HttpProxyClientPool {
    private static final int MAX_CONNECTING_PER_ENDPOINT = 8;

    /** Connection factory used by the pool to create a new upstream transport. */
    @FunctionalInterface
    interface Connector {
        ChannelFuture connect(HttpEndpoint endpoint, HttpClientConfig config);
    }

    /** Acquisition failure reported when pending requests reach an endpoint or global queue limit. */
    public static final class PoolOverloadedException extends IOException {
        /** Creates a pool overloaded exception with default field values. */
        public PoolOverloadedException() { super("Gateway connection queue is full"); }
    }

    /**
     * Acquisition failure that identifies whether the deadline expired in the wait queue or during connect.
     */
    public static final class AcquisitionTimeoutException extends TimeoutException {
        /** Connecting. */
        private final boolean connecting;
        AcquisitionTimeoutException(boolean connecting) {
            super(connecting ? "Upstream connection timed out" : "Upstream queue wait timed out");
            this.connecting = connecting;
        }
        /**
         * Reports the acquisition phase when the deadline expired.
         *
         * @return true during connect, or false during the queue wait
         */
        public boolean wasConnecting() { return connecting; }
    }

    /** Pool counters, endpoint-specific transport settings, and idle slots for one upstream endpoint. */
    private static final class EndpointPool {
        final HttpEndpoint endpoint;
        final HttpClientConfig config;
        final ArrayDeque<Slot> idle = new ArrayDeque<>();
        volatile int connections, pending, waiters, idleCount;
        volatile long hits, misses, created, connFail, released, discarded, evicted;
        EndpointPool(HttpEndpoint endpoint, HttpClientConfig base) {
            this.endpoint = endpoint;
            config = new HttpClientConfig(base);
            config.setSsl(endpoint.getHttpScheme() == HttpScheme.HTTPS);
        }
    }

    /** Tracks one upstream connection through connect, lease, return and removal. */
    private static final class Slot {
        final EndpointPool pool;
        HttpMessageSocket<HttpServerResponse> socket;
        boolean removed, leased;
        long idleSince;
        Slot(EndpointPool pool) { this.pool = pool; }
    }

    /** Cancellation is safe even before admission by the pool. */
    public final class Acquisition {
        private final HttpEndpoint endpoint;
        private final Promise<HttpMessageSocket<HttpServerResponse>> promise = Promise.promise();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final long deadline = System.nanoTime()
                + TimeUnit.MILLISECONDS.toNanos(baseConfig.getAcquireTimeout());
        private EndpointPool pool;
        private ChannelFuture connect;
        private ScheduledFuture<?> timer;
        private boolean queued, done;
        private Acquisition(HttpEndpoint endpoint) { this.endpoint = endpoint; }
        /** {@return the future} */
        public Future<HttpMessageSocket<HttpServerResponse>> future() { return promise.future(); }
        /**
         * Cancels admission or acquisition for this request. Late transport completions are discarded or returned to the pool.
         */
        public void cancel() {
            cancelled.set(true);
            execute(() -> fail(this, new CancellationException("Acquisition cancelled")));
        }
    }

    private final Context context;
    private final HttpClientConfig baseConfig;
    private final EventLoopGroup eventLoopGroup;
    private final EventLoop control;
    private final int maxIdlePerEndpoint;
    private final Connector connector;
    private final HttpEndpointHealth health;
    private final Map<String, EndpointPool> pools = new ConcurrentHashMap<>();
    private final Map<HttpMessageSocket<HttpServerResponse>, Slot> sockets = new IdentityHashMap<>();
    private final ArrayDeque<Acquisition> waiters = new ArrayDeque<>();
    private final Set<Acquisition> acquisitions = Collections.newSetFromMap(new IdentityHashMap<>());
    private volatile int totalConnections;
    private volatile boolean closed;
    private boolean pumping;

    /**
     * Creates the gateway's shared upstream pool using a supplied I/O group.
     *
     * @param context hosting AppRook context
     * @param config settings to use
     * @param group event loop group for upstream connections
     * @param workers worker count used when resolving idle pool sizing
     */
    public HttpProxyClientPool(Context context, HttpClientConfig config, EventLoopGroup group, int workers) {
        this(context, config, group, workers, null);
    }
    HttpProxyClientPool(Context context, HttpClientConfig config, EventLoopGroup group, int workers, Connector connector) {
        this.context = Objects.requireNonNull(context, "context");
        this.baseConfig = Objects.requireNonNull(config, "config");
        this.eventLoopGroup = Objects.requireNonNull(group, "group");
        this.control = group.next();
        this.maxIdlePerEndpoint = config.resolveMaxPoolSizePerEndpoint(workers);
        this.connector = connector == null ? this::connect : connector;
        this.health = new HttpEndpointHealth(config.getEndpointFailureThreshold(), config.getEndpointRecoveryDelay());
    }
    /**
     * Creates an upstream pool using the supplied loop group.
     *
     * @param context hosting AppRook context
     * @param config settings to use
     * @param group event loop group for upstream connections
     */
    public HttpProxyClientPool(Context context, HttpClientConfig config, EventLoopGroup group) {
        this(context, config, group, config.getEventLoopGroupThreads());
    }
    /** {@return the base configuration} */
    public HttpClientConfig getConfig() { return baseConfig; }
    /** {@return the health} */
    public HttpEndpointHealth health() { return health; }
    /** {@return whether this HTTP proxy client pool is closed} */
    public boolean isClosed() { return closed; }
    /** {@return the event loop group} */
    public EventLoopGroup getEventLoopGroup() { return eventLoopGroup; }
    /** {@return the total connections} */
    public int totalConnections() { return totalConnections; }
    /** {@return the total idle sockets} */
    public int totalIdleSockets() { return pools.values().stream().mapToInt(p -> p.idleCount).sum(); }
    /** {@return the total pending connects} */
    public int totalPendingConnects() { return pools.values().stream().mapToInt(p -> p.pending).sum(); }

    /**
     * Returns future for the HTTP server response result.
     *
     * @param endpoint endpoint for this operation
     * @return future for the HTTP server response result
     */
    public Future<HttpMessageSocket<HttpServerResponse>> acquire(HttpEndpoint endpoint) {
        return acquireCancellable(endpoint).future();
    }
    /**
     * Requests an upstream connection or admission to its wait queue.
     *
     * @param endpoint upstream endpoint to connect to
     * @return acquisition handle that can be cancelled
     */
    public Acquisition acquireCancellable(HttpEndpoint endpoint) {
        Acquisition a = new Acquisition(Objects.requireNonNull(endpoint, "endpoint"));
        execute(() -> admit(a));
        return a;
    }
    private void admit(Acquisition a) {
        if (closed || a.cancelled.get()) {
            fail(a, closed ? new IOException("Pool closed") : new CancellationException());
            return;
        }
        a.pool = pools.computeIfAbsent(key(a.endpoint), k -> new EndpointPool(a.endpoint, baseConfig));
        acquisitions.add(a);
        a.timer = control.schedule(() -> fail(a, new AcquisitionTimeoutException(a.connect != null)),
                Math.max(0, a.deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        if (start(a)) return;
        if (waiters.size() >= baseConfig.getMaxPendingAcquires()
                || a.pool.waiters >= baseConfig.getMaxPendingAcquiresPerEndpoint()) {
            fail(a, new PoolOverloadedException());
            return;
        }
        a.queued = true;
        a.pool.waiters++;
        waiters.addLast(a);
    }

    /** Returns false only when capacity is temporarily unavailable. */
    private boolean start(Acquisition a) {
        if (a.cancelled.get() || System.nanoTime() >= a.deadline) {
            fail(a, a.cancelled.get() ? new CancellationException()
                    : new AcquisitionTimeoutException(false));
            return true;
        }
        Slot slot;
        while ((slot = a.pool.idle.pollFirst()) != null) {
            a.pool.idleCount--;
            if (!reusable(slot.socket) || expired(slot, baseConfig.getIdleSocketTimeout())) {
                closeSlot(slot);
                continue;
            }
            slot.leased = true;
            clearHandlers(slot.socket);
            a.pool.hits++;
            succeed(a, slot.socket);
            return true;
        }
        if (a.pool.connections >= baseConfig.getMaxConnectionsPerEndpoint()
                || a.pool.pending >= MAX_CONNECTING_PER_ENDPOINT) return false;
        if (totalConnections >= baseConfig.getMaxTotalConnections()) {
            // Idle sockets for another service must not monopolize the global cap.
            for (EndpointPool pool : pools.values()) {
                Slot idle = pool.idle.pollFirst();
                if (idle != null) { pool.idleCount--; closeSlot(idle); break; }
            }
            if (totalConnections >= baseConfig.getMaxTotalConnections()) return false;
        }
        if (a.queued) { waiters.remove(a); a.pool.waiters--; a.queued = false; }
        Slot reserved = new Slot(a.pool);
        totalConnections++;
        a.pool.connections++;
        a.pool.pending++;
        a.pool.misses++;
        try {
            a.connect = Objects.requireNonNull(connector.connect(a.endpoint, a.pool.config));
        } catch (Throwable failure) {
            a.pool.pending--;
            a.pool.connFail++;
            removeSlot(reserved);
            fail(a, failure);
            return true;
        }
        @SuppressWarnings("unchecked")
        HttpMessageSocket<HttpServerResponse> socket = (HttpMessageSocket<HttpServerResponse>) a.connect.channel();
        reserved.socket = socket;
        sockets.put(socket, reserved);
        socket.closeFuture().addListener(f -> execute(() -> removeSlot(reserved)));
        a.connect.addListener(f -> execute(() -> connected(a, reserved, f.isSuccess(), f.cause())));
        return true;
    }
    private void connected(Acquisition a, Slot slot, boolean success, Throwable failure) {
        a.pool.pending--;
        a.connect = null;
        if (!success) a.pool.connFail++; else a.pool.created++;
        boolean expired = System.nanoTime() >= a.deadline;
        if (a.done || closed || a.cancelled.get() || expired || !success || !reusable(slot.socket)) {
            closeSlot(slot);
            if (!a.done) fail(a, expired ? new AcquisitionTimeoutException(true)
                    : failure != null ? failure : new IOException("Upstream connection closed"));
        } else {
            slot.leased = true;
            succeed(a, slot.socket);
        }
        pump();
    }
    private void succeed(Acquisition a, HttpMessageSocket<HttpServerResponse> socket) {
        complete(a);
        a.promise.complete(socket);
    }
    private void fail(Acquisition a, Throwable failure) {
        if (a.done) return;
        complete(a);
        if (a.connect != null) {
            ChannelFuture connect = a.connect;
            a.connect = null;
            connect.channel().close();
            connect.cancel(false);
        }
        a.promise.fail(failure);
        pump();
    }
    private void complete(Acquisition a) {
        a.done = true;
        acquisitions.remove(a);
        if (a.timer != null) a.timer.cancel(false);
        if (a.queued) { waiters.remove(a); a.pool.waiters--; a.queued = false; }
    }
    private void pump() {
        if (pumping || closed) return;
        pumping = true;
        try {
            // Snapshot permits synchronous completion/cancellation without iterator reentrancy.
            for (Acquisition a : new ArrayList<>(waiters)) if (!a.done) start(a);
        } finally { pumping = false; }
    }

    /**
     * Returns a leased socket to the pool after the exchange if it is still reusable.
     *
     * @param endpoint endpoint from which the socket was borrowed
     * @param socket leased upstream socket
     */
    public void release(HttpEndpoint endpoint, HttpMessageSocket<HttpServerResponse> socket) {
        if (socket == null) return;
        execute(() -> {
            Slot slot = sockets.get(socket);
            if (slot == null || closed || !key(slot.pool.endpoint).equals(key(endpoint)) || !reusable(socket)) {
                socket.close();
                return;
            }
            if (!slot.leased) return;
            slot.leased = false;
            clearHandlers(socket);
            if (slot.pool.idleCount >= maxIdlePerEndpoint) {
                slot.pool.discarded++;
                closeSlot(slot);
            } else {
                slot.idleSince = System.nanoTime();
                slot.pool.idle.addLast(slot);
                slot.pool.idleCount++;
                slot.pool.released++;
            }
            pump();
        });
    }
    /**
     * Discards a socket that should not be reused and releases its pool slot.
     *
     * @param socket upstream socket to discard
     */
    public void invalidate(HttpMessageSocket<HttpServerResponse> socket) {
        if (socket != null) socket.close(); // closeFuture owns reservation cleanup
    }
    private void closeSlot(Slot slot) {
        if (slot.socket == null) removeSlot(slot); else slot.socket.close();
    }
    private void removeSlot(Slot slot) {
        if (slot.removed) return;
        slot.removed = true;
        if (slot.socket != null) sockets.remove(slot.socket);
        if (slot.pool.idle.remove(slot)) slot.pool.idleCount--;
        slot.pool.connections--;
        totalConnections--;
        control.execute(this::pump);
    }
    /**
     * Closes sockets that have exceeded the supplied idle period.
     *
     * @param maxIdleMs maximum idle duration in milliseconds
     */
    public void evictIdleSockets(long maxIdleMs) {
        if (maxIdleMs <= 0) return;
        execute(() -> {
            for (EndpointPool pool : pools.values()) {
                while (!pool.idle.isEmpty() && expired(pool.idle.peekFirst(), maxIdleMs)) {
                    Slot slot = pool.idle.removeFirst();
                    pool.idleCount--;
                    pool.evicted++;
                    closeSlot(slot);
                }
            }
        });
    }
    /** Closes the pool, rejects further admission and releases tracked connections. */
    public void closeAll() {
        execute(() -> {
            closed = true;
            for (Acquisition a : new ArrayList<>(acquisitions)) fail(a, new IOException("Pool closed"));
            for (Slot slot : new ArrayList<>(sockets.values())) closeSlot(slot);
        });
    }
    private ChannelFuture connect(HttpEndpoint endpoint, HttpClientConfig config) {
        HttpClient httpClient = new HttpClient(context, config, eventLoopGroup);
        httpClient.setRemoteAddress(SocketAddress.inetSocketAddress(endpoint.getPort(), endpoint.getHost()));
        Bootstrap bootstrap = new Bootstrap().group(eventLoopGroup).channel(HttpMessageSocket.class)
                .handler(new HttpClientInitializer(httpClient, config, null));
        config.initSocketWorker(bootstrap, false);
        bootstrap.option(ChannelOption.AUTO_READ, false);
        return bootstrap.connect(endpoint.getHost(), endpoint.getPort());
    }
    private void execute(Runnable action) {
        if (control.inEventLoop()) action.run(); else control.execute(action);
    }
    private static boolean reusable(HttpMessageSocket<?> socket) { return socket.isOpen() && socket.isActive(); }
    private static boolean expired(Slot slot, long ms) {
        return ms > 0 && System.nanoTime() - slot.idleSince >= TimeUnit.MILLISECONDS.toNanos(ms);
    }
    private static String key(HttpEndpoint endpoint) {
        return endpoint.getHttpScheme().name() + "://" + endpoint.getHost() + ":" + endpoint.getPort();
    }
    private static void clearHandlers(HttpMessageSocket<HttpServerResponse> socket) {
        socket.handler(null);
        socket.onExceptionCaught(null);
        socket.onConnectionClosed(null);
        HttpClientHandlerAdapter adapter = socket.pipeline().get(HttpClientHandlerAdapter.class);
        if (adapter != null) adapter.resetForReuse();
    }
    /**
     * Diagnostic snapshot of connection counts and cumulative pool counters for one upstream endpoint.
     */
    public static final class EndpointSnapshot {
        /** Endpoint key. */
        public final String endpointKey;
        /** Idle. */
        public final int idle, pending, waiters, connections;
        /** Hits. */
        public final long hits, misses, created, connFail, released, discarded, evicted;
        EndpointSnapshot(String key, EndpointPool pool) {
            endpointKey = key; idle = pool.idleCount; pending = pool.pending;
            waiters = pool.waiters; connections = pool.connections;
            hits = pool.hits; misses = pool.misses; created = pool.created; connFail = pool.connFail;
            released = pool.released; discarded = pool.discarded; evicted = pool.evicted;
        }
    }
    /**
     * Collects the counters for currently tracked upstream endpoints.
     *
     * @return snapshots of connection counts and activity
     */
    public List<EndpointSnapshot> endpointSnapshots() {
        List<EndpointSnapshot> result = new ArrayList<>();
        pools.forEach((key, pool) -> result.add(new EndpointSnapshot(key, pool)));
        return result;
    }
    /**
     * Formats the pool's connection and wait counters for diagnostics.
     *
     * @return diagnostic summary
     */
    public String getStats() {
        StringBuilder result = new StringBuilder("ProxyClientPoolStats{connections=")
                .append(totalConnections).append('/').append(baseConfig.getMaxTotalConnections());
        for (EndpointSnapshot p : endpointSnapshots()) {
            result.append(", ").append(p.endpointKey).append("{connections=").append(p.connections)
                    .append(", idle=").append(p.idle).append(", pending=").append(p.pending)
                    .append(", waiters=").append(p.waiters).append(", hits=").append(p.hits)
                    .append(", misses=").append(p.misses).append('}');
        }
        return result.append('}').toString();
    }
}
