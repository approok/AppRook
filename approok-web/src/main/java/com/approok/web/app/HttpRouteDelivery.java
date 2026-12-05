package com.approok.web.app;

import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.Supplier;
import com.approok.core.app.AppRookApplication;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.json.JsonObject;
import com.approok.core.message.AbstractInteractMessage;
import com.approok.core.message.TCPMessage;
import io.netty.channel.EventLoop;
import io.netty.util.concurrent.ScheduledFuture;

/** Latest value per peer, bounded in-flight delivery, and retries only for unacknowledged work. */
final class HttpRouteDelivery implements AutoCloseable {
    private final AppRookApplication application;
    private final EventLoop loop;
    private final Map<String, Job> jobs = new HashMap<>();
    private final Set<Job> ready = new LinkedHashSet<>();
    private final int limit;
    private final long timeoutMillis, retryMillis;
    private int active;
    private volatile boolean closed;
    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private boolean drainScheduled;
    /** Delivery update waiting to be coalesced into an active job on the context loop. */
    private record Pending(ClusterNode node, Object connection, int code, Supplier<JsonObject> payload,
            Predicate<AbstractInteractMessage> accepted) {}
    private ScheduledFuture<?> pumpTimer;
    /**
     * Delivery state for a route update, including its current request, retry timer and payload version.
     */
    private static final class Job {
        final ClusterNode node;
        final Object connection;
        final int code;
        Supplier<JsonObject> payload;
        Predicate<AbstractInteractMessage> accepted;
        long version;
        int failures;
        TCPMessage request;
        ScheduledFuture<?> timer;
        Job(ClusterNode node, Object connection, int code) { this.node = node; this.connection = connection; this.code = code; }
    }
    HttpRouteDelivery(AppRookApplication application) { this(application, 16, 2000, 200); }
    HttpRouteDelivery(AppRookApplication application, int limit, long timeoutMillis, long retryMillis) {
        this.application = application; this.loop = application.getContextEventLoopGroup().next();
        this.limit = limit; this.timeoutMillis = timeoutMillis; this.retryMillis = retryMillis;
    }
    void submit(ClusterNode node, int code, JsonObject payload, Predicate<AbstractInteractMessage> accepted) {
        submit(node, code, () -> payload, accepted);
    }
    void submit(ClusterNode node, int code, Supplier<JsonObject> payload, Predicate<AbstractInteractMessage> accepted) {
        enqueue(node.id(), new Pending(node, node.getComSocket(), code, payload, accepted));
    }
    void remove(String nodeId) { enqueue(nodeId, null); }
    private void enqueue(String id, Pending value) {
        synchronized (pending) {
            if (closed) return;
            pending.put(id, value); // Coalesce before entering Netty's queue, including during large bursts.
            if (!drainScheduled) { drainScheduled = true; loop.execute(this::drain); }
        }
    }
    private void drain() {
        Map<String, Pending> batch;
        synchronized (pending) { batch = new LinkedHashMap<>(pending); pending.clear(); drainScheduled = false; }
        if (closed) return;
        batch.forEach((id, update) -> {
            Job job = jobs.get(id);
            if (job != null && (update == null || job.node != update.node || job.connection != update.connection)) {
                remove(job); job = null;
            }
            if (update == null) return;
            if (job == null) { job = new Job(update.node, update.connection, update.code); jobs.put(id, job); }
            job.payload = update.payload; job.accepted = update.accepted; job.version++;
            if (job.request == null && job.timer == null) ready.add(job);
        });
        schedulePump();
    }
    private void schedulePump() {
        if (!closed && pumpTimer == null && !ready.isEmpty() && active < limit)
            pumpTimer = loop.schedule(() -> { pumpTimer = null; pump(); }, 25, TimeUnit.MILLISECONDS);
    }
    private boolean current(Job job) {
        return application.cluster().getNodes().get(job.node.id()) == job.node
                && job.connection == job.node.getComSocket() && job.node.getComSocket() != null && job.node.getComSocket().isActive();
    }
    private void pump() {
        while (!closed && active < limit && !ready.isEmpty()) {
            Job job = ready.iterator().next(); ready.remove(job);
            if (!current(job)) { remove(job); continue; }
            TCPMessage request = new TCPMessage().setCode(job.code);
            job.request = request; active++;
            long version = job.version;
            Predicate<AbstractInteractMessage> accepted = job.accepted;
            job.timer = loop.schedule(() -> complete(job, request, version, accepted, null), timeoutMillis, TimeUnit.MILLISECONDS);
            try {
                request.setPayload(job.payload.get().toBuffer());
                application.cluster().getCommunicationSpi().send(job.node, request, (int) timeoutMillis,
                        response -> loop.execute(() -> complete(job, request, version, accepted, response)));
            } catch (RuntimeException failed) { complete(job, request, version, accepted, null); }
        }
    }
    private void complete(Job job, TCPMessage request, long version, Predicate<AbstractInteractMessage> accepted,
            AbstractInteractMessage response) {
        if (closed || jobs.get(job.node.id()) != job || job.request != request) return;
        application.cluster().getCommunicationSpi().cancelRequest(request.getId());
        job.request = null; active--;
        if (job.timer != null) job.timer.cancel(false);
        job.timer = null;
        if (!current(job)) { remove(job); schedulePump(); return; }
        boolean success = false;
        try { success = response != null && response.succeeded()
                && job.node.id().equals(response.getNodeId()) && response.getSocket() == job.connection && accepted.test(response); }
        catch (RuntimeException invalidResponse) { /* Retain latest work and retry. */ }
        if (success) {
            job.failures = 0;
            if (job.version == version) remove(job); else ready.add(job);
        } else {
            long delay = Math.min(30_000, retryMillis * (1L << Math.min(job.failures++, 8)));
            job.timer = loop.schedule(() -> {
                job.timer = null;
                if (jobs.get(job.node.id()) == job && !closed) { ready.add(job); schedulePump(); }
            }, delay + ThreadLocalRandom.current().nextLong(Math.max(1, delay / 4)), TimeUnit.MILLISECONDS);
        }
        schedulePump();
    }
    private void remove(Job job) {
        jobs.remove(job.node.id(), job); ready.remove(job);
        if (job.timer != null) { job.timer.cancel(false); job.timer = null; }
        if (job.request != null) {
            application.cluster().getCommunicationSpi().cancelRequest(job.request.getId());
            job.request = null; active--;
        }
    }
    @Override public void close() {
        synchronized (pending) { if (closed) return; closed = true; pending.clear(); }
        loop.execute(() -> {
            if (pumpTimer != null) pumpTimer.cancel(false);
            for (Job job : new ArrayList<>(jobs.values())) remove(job);
        });
    }
}
