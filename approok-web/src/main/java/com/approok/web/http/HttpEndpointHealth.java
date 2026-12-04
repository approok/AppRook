package com.approok.web.http;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/** Shared transport health. An expired open circuit admits exactly one recovery probe. */
public final class HttpEndpointHealth {
    /** Transport circuit state controlling admission to an endpoint. */
    public enum Status { /** Closed. */ CLOSED, /** Open. */ OPEN, /** Half open. */ HALF_OPEN }
    /** Read-only result of the same admission gate used by the proxy. */
    public enum Admission { READY, PROBE_ELIGIBLE, BLOCKED }
    /**
     * Point-in-time health data for one upstream endpoint.
     *
     * @param status observed circuit state
     * @param consecutiveFailures current failure count
     * @param retryAfterMillis remaining delay in milliseconds for an open circuit, or zero when no delay applies
     */
    public record Snapshot(Status status, int consecutiveFailures, long retryAfterMillis) {}
    /** Mutable health counters and generation kept under the endpoint's monitor. */
    private static final class State {
        long generation, retryAt;
        int failures;
        Status status = Status.CLOSED;
    }
    private final Map<HttpEndpoint, State> states = new ConcurrentHashMap<>();
    private final int failureThreshold;
    private final long recoveryDelay;
    private final LongSupplier clock;

    /**
     * Creates shared upstream health tracking with a monotonic clock.
     *
     * @param failureThreshold positive count before the circuit opens
     * @param recoveryDelayMillis positive delay before the first retry, in milliseconds
     * @throws IllegalArgumentException if either limit is nonpositive
     */
    public HttpEndpointHealth(int failureThreshold, long recoveryDelayMillis) {
        this(failureThreshold, recoveryDelayMillis, System::nanoTime);
    }
    HttpEndpointHealth(int failureThreshold, long recoveryDelayMillis, LongSupplier clock) {
        if (failureThreshold < 1 || recoveryDelayMillis < 1) throw new IllegalArgumentException("Health limits must be positive");
        this.failureThreshold = failureThreshold;
        this.recoveryDelay = TimeUnit.MILLISECONDS.toNanos(recoveryDelayMillis);
        this.clock = Objects.requireNonNull(clock);
    }
    /**
     * Checks whether an endpoint is eligible without reserving its recovery probe.
     *
     * @param endpoint upstream endpoint to check
     * @return whether the endpoint is eligible at the time of the check
     */
    public boolean isAvailable(HttpEndpoint endpoint) {
        State state = states.get(endpoint);
        if (state == null) return true;
        synchronized (state) { return available(state); }
    }
    private boolean available(State state) {
        return state.status == Status.CLOSED || state.status == Status.OPEN && clock.getAsLong() - state.retryAt >= 0;
    }

    /** Observes the circuit without acquiring the recovery probe. */
    public Admission admission(HttpEndpoint endpoint) {
        State state = states.get(endpoint);
        if (state == null) return Admission.READY;
        synchronized (state) {
            if (!available(state)) return Admission.BLOCKED;
            return state.status == Status.CLOSED ? Admission.READY : Admission.PROBE_ELIGIBLE;
        }
    }
    /**
     * Attempts to reserve admission to the endpoint. A circuit past its retry delay admits one
     * recovery probe. Settle the permit once the exchange succeeds, fails or is cancelled.
     *
     * @param endpoint upstream endpoint to use
     * @return admission permit, or {@code null} if the endpoint is currently unavailable
     */
    public Permit tryAcquire(HttpEndpoint endpoint) {
        State state = states.computeIfAbsent(endpoint, ignored -> new State());
        synchronized (state) {
            if (!available(state)) return null;
            boolean probe = state.status == Status.OPEN;
            if (probe) state.status = Status.HALF_OPEN;
            return new Permit(state, state.generation, probe);
        }
    }
    /**
     * Single-use admission to an endpoint, possibly as its only recovery probe. Settle it with the
     * transport outcome so health can admit or exclude future traffic. Repeated settlements have no effect.
     */
    public final class Permit {
        private final State state;
        private final long generation;
        private final boolean probe;
        private boolean completed;
        private Permit(State state, long generation, boolean probe) {
            this.state = state; this.generation = generation; this.probe = probe;
        }
        /** Records a successful exchange and resets the relevant failure counter. */
        public void succeeded() { complete(1); }
        /** Records an upstream transport failure. A failed recovery probe reopens the circuit. */
        public void failed() { complete(-1); }
        /**
         * Returns admission without counting a failure. Use for client cancellation, local queue
         * pressure or an overall deadline that cannot be attributed to the endpoint.
         */
        public void cancelled() { complete(0); }
        private void complete(int outcome) {
            synchronized (state) {
                if (completed) return;
                completed = true;
                // A response from before the circuit opened cannot close a newer circuit/probe.
                if (generation != state.generation) return;
                if (outcome > 0) {
                    state.failures = 0;
                    state.status = Status.CLOSED;
                    if (probe) state.generation++;
                } else if (outcome < 0) {
                    if (++state.failures >= failureThreshold || probe) {
                        state.status = Status.OPEN;
                        state.retryAt = clock.getAsLong() + recoveryDelay;
                        state.generation++;
                    }
                } else if (probe) {
                    state.status = Status.OPEN;
                    state.generation++;
                }
            }
        }
    }
    /**
     * Reads the endpoint's current counters and retry delay.
     *
     * @param endpoint upstream endpoint to inspect
     * @return snapshot, using a healthy default for an endpoint without state
     */
    public Snapshot snapshot(HttpEndpoint endpoint) {
        State state = states.get(endpoint);
        if (state == null) return new Snapshot(Status.CLOSED, 0, 0);
        synchronized (state) {
            long remaining = state.status == Status.OPEN ? Math.max(0, state.retryAt - clock.getAsLong()) : 0;
            return new Snapshot(state.status, state.failures, TimeUnit.NANOSECONDS.toMillis(remaining));
        }
    }
    /**
     * Explicit bulk cleanup for callers managing a complete endpoint inventory.
     *
     * @param endpoints endpoints for this operation
     */
    public void retainEndpoints(Set<HttpEndpoint> endpoints) { states.keySet().retainAll(endpoints); }
    /**
     * Called when the last catalog owner departs or changes its HTTP endpoint.
     *
     * @param endpoint endpoint for this operation
     */
    public void forget(HttpEndpoint endpoint) { states.remove(endpoint); }
}
