package com.approok.core.socket.tcp;

import java.io.Serializable;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;

import io.netty.channel.Channel;
import io.netty.buffer.ByteBuf;
import io.netty.handler.codec.TooLongFrameException;

/** Per-context accounting for inbound frames. A reservation is held until synchronous delivery returns. */
public final class TcpMemoryBudget {
    /** SIMPLE uses hard limits, ADVANCED adds soft throttling and ADAPTIVE also observes heap pressure. */
    public enum Mode { SIMPLE, ADVANCED, ADAPTIVE }

    /**
     * Immutable transport settings. Omitted values select finite defaults.
     * @param mode admission policy
     * @param totalBytes maximum simultaneous inbound frame capacity, including the discovery reserve
     * @param reservedBytes portion protected from ordinary traffic for discovery and membership
     * @param connectionBytes soft water mark for a single data connection in advanced and adaptive modes
     * @param pressurePercent soft threshold as a percentage of the available data budget or heap
     * @param criticalPercent heap percentage at which adaptive admission rejects new work
     */
    public record Settings(Mode mode, Long totalBytes, Long reservedBytes, Long connectionBytes,
            Integer pressurePercent, Integer criticalPercent) implements Serializable {
        /** Validate the settings as one snapshot before allocating buffers. */
        public Settings {
            if (mode == null) mode = Mode.SIMPLE;
            if (totalBytes == null) totalBytes = 64L << 20;
            if (reservedBytes == null) reservedBytes = Math.max(1, totalBytes / 8);
            if (totalBytes < 2 || reservedBytes < 1 || reservedBytes >= totalBytes)
                throw new IllegalArgumentException("Invalid TCP total or discovery reserve");
            long dataBytes = totalBytes - reservedBytes;
            if (connectionBytes == null) connectionBytes = Math.max(1, dataBytes / 2);
            if (pressurePercent == null) pressurePercent = 80;
            if (criticalPercent == null) criticalPercent = 95;
            if (connectionBytes < 1 || connectionBytes > dataBytes || pressurePercent < 1
                    || pressurePercent >= criticalPercent || criticalPercent > 100)
                throw new IllegalArgumentException("Invalid TCP connection or pressure threshold");
        }

        /** {@return a bounded simple configuration} */
        public static Settings defaults() { return new Settings(null, null, null, null, null, null); }
    }

    private final Settings settings;
    private final long dataLimit;
    private final IntSupplier heapPercent;
    private final Map<Reservation, Long> data = new IdentityHashMap<>();
    private long used;
    private long dataUsed;
    private boolean pausePending;

    /** @param settings immutable context settings */
    public TcpMemoryBudget(Settings settings) {
        this(settings, () -> {
            var runtime = Runtime.getRuntime();
            return (int) (100.0 * (runtime.totalMemory() - runtime.freeMemory()) / runtime.maxMemory());
        });
    }

    TcpMemoryBudget(Settings settings, IntSupplier heapPercent) {
        this.settings = settings;
        this.dataLimit = settings.totalBytes() - settings.reservedBytes();
        this.heapPercent = heapPercent;
    }

    private int pressure() {
        return settings.mode() == Mode.ADAPTIVE ? heapPercent.getAsInt() : 0;
    }

    /** {@return whether new application work should receive an overload failure} */
    public synchronized boolean overloaded() {
        return dataUsed >= dataLimit || discoveryOverloaded();
    }

    /** {@return whether even the protected reserve is full or adaptive heap pressure is critical} */
    public synchronized boolean discoveryOverloaded() {
        return used >= settings.totalBytes() || pressure() >= settings.criticalPercent();
    }

    synchronized long usedBytes() { return used; }

    /** {@return a generic failure for existing request/reply transports, without local diagnostics} */
    public static IllegalStateException rejection() {
        var error = new IllegalStateException("OVERLOADED");
        error.setStackTrace(new StackTraceElement[0]);
        return error;
    }

    /**
     * Begin tracking one inbound message. Only the local channel role selects reserve access.
     * @param channel receiving channel
     * @param discovery true on dedicated membership and discovery transports
     * @return an empty reservation to close on delivery, error or disconnect
     */
    public Reservation begin(Channel channel, boolean discovery) {
        return new Reservation(channel, discovery);
    }

    /** Byte capacity retained for one incomplete or synchronously dispatched message. */
    public final class Reservation implements AutoCloseable {
        private final Channel channel;
        private final boolean discovery;
        private long bytes;
        private boolean closed;

        private Reservation(Channel channel, boolean discovery) {
            this.channel = channel;
            this.discovery = discovery;
        }

        /**
         * Charge the buffer capacity before allocating or expanding it.
         * @param buffer existing partial body, or null
         * @param required number of body bytes after appending
         * @param limit frame size ceiling
         * @return a buffer with room to append the fragment
         */
        public ByteBuf ensureCapacity(ByteBuf buffer, int required, int limit) {
            if (buffer != null && buffer.capacity() >= required) return buffer;
            long preferred = buffer == null ? required : Math.max(required, Math.min(limit, 2L * buffer.capacity()));
            int capacity = (int) reserve(required, preferred);
            return buffer == null ? channel.alloc().buffer(capacity, limit) : buffer.capacity(capacity);
        }

        /**
         * Charge only the increase in retained capacity, before growing the receive buffer.
         * @param capacity required total bytes for this frame
         * @throws TooLongFrameException when retaining this frame would exceed the budget
         */
        public void growTo(long capacity) {
            reserve(capacity, capacity);
        }

        private long reserve(long required, long preferred) {
            Channel slow = null;
            boolean reject;
            long capacity;
            synchronized (TcpMemoryBudget.this) {
                if (closed || required < bytes) throw new IllegalStateException("Invalid inbound reservation");
                long headroom = settings.totalBytes() - used;
                if (!discovery) headroom = Math.min(headroom, dataLimit - dataUsed);
                // Select optional spare capacity and charge it against the same snapshot.
                capacity = preferred - bytes <= headroom ? preferred : required;
                long growth = capacity - bytes;
                if (growth == 0) return capacity;
                reject = growth > headroom;
                if (!reject) {
                    bytes = capacity;
                    used += growth;
                    if (!discovery) {
                        dataUsed += growth;
                        data.put(this, capacity);
                    }
                }
                boolean soft = settings.mode() != Mode.SIMPLE && (capacity >= settings.connectionBytes()
                        || dataUsed >= dataLimit * (settings.pressurePercent() / 100.0)
                        || pressure() >= settings.pressurePercent());
                if (!pausePending && (reject || !discovery && soft)) {
                    long largest = 0;
                    for (var entry : data.entrySet()) {
                        if (entry.getValue() > largest) {
                            largest = entry.getValue();
                            slow = entry.getKey().channel;
                        }
                    }
                    pausePending = slow != null;
                }
            }
            if (slow != null) pause(slow);
            if (reject) throw new TooLongFrameException("OVERLOADED");
            return capacity;
        }

        @Override public void close() {
            synchronized (TcpMemoryBudget.this) {
                if (closed) return;
                closed = true;
                used -= bytes;
                if (!discovery) {
                    dataUsed -= bytes;
                    data.remove(this);
                }
            }
        }
    }

    // Never block an event loop or suspend a connection indefinitely waiting for its own last fragment.
    private void pause(Channel channel) {
        try {
            channel.eventLoop().execute(() -> {
                if (!channel.isActive() || !channel.config().isAutoRead()) {
                    resumed();
                    return;
                }
                channel.config().setAutoRead(false);
                try {
                    channel.eventLoop().schedule(() -> {
                        try {
                            if (channel.isActive()) channel.config().setAutoRead(true);
                        } finally { resumed(); }
                    }, 10, TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException shuttingDown) {
                    resumed();
                    channel.close();
                }
            });
        } catch (RejectedExecutionException shuttingDown) {
            resumed();
        }
    }

    private synchronized void resumed() { pausePending = false; }
}
