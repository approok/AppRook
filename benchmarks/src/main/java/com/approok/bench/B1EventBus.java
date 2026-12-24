package com.approok.bench;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;

import org.HdrHistogram.Histogram;
import org.HdrHistogram.Recorder;

import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.cluster.ClusterNode;
import com.approok.core.eventbus.EventBus;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.type.TcpMessageCode;

/**
 * B1: EventBus request/reply in one runtime or over the TCP mesh.
 *
 * <p>Workers register an echo consumer on {@code bench.b1.echo}. A driver keeps a fixed number of
 * requests in flight (closed loop) or sends at a fixed rate (open loop, latency measured from the
 * intended send time so queueing delay is not hidden). Run several drivers in parallel and combine
 * their files with {@code merge} to load large clusters.
 */
final class B1EventBus {
    static final String ECHO = "bench.b1.echo";

    private B1EventBus() {
    }

    /** Registers the echo consumer. {@code --reply-bytes} (default: same as request) sets the reply size. */
    static void registerWorker(EventBus bus, Args a) {
        int replyBytes = a.integer("reply-bytes", -1);
        byte[] fixedReply = replyBytes < 0 ? null : new byte[replyBytes];
        bus.consumer(ECHO, m -> {
            Buffer reply = fixedReply == null ? m.getMessageBody() : Buffer.buffer(fixedReply);
            try {
                m.replySuccess(reply);
            } finally {
                if (reply != null) reply.release();
            }
        });
    }

    static Map<String, Object> drive(Node node, Args a) throws Exception {
        return drive(node, a, null);
    }

    static Map<String, Object> drive(Node node, Args a, ClusterNode requiredWorker) throws Exception {
        int payload = a.integer("payload-bytes", 256);
        int inflight = a.integer("inflight", 64);
        long rate = a.lng("rate", 0); // requests/s, 0 = closed loop
        int warmupS = a.integer("warmup-s", 10);
        int durationS = a.integer("duration-s", 30);
        if (payload < 0 || inflight < 1 || rate < 0 || rate > 1_000_000_000L || warmupS < 0 || durationS < 1) {
            throw new IllegalArgumentException("Invalid B1 payload, inflight, rate, warmup or duration");
        }
        String route = a.str("route", "lookup");
        boolean localClosedLoop = rate == 0 && "local".equals(route);
        boolean verifyEcho = a.bool("verify-echo", false);
        int timeoutMs = a.integer("timeout-ms", 60_000);
        EventBus bus = node.app.eventBus();
        List<ClusterNode> targets = "direct".equals(route) ? consumerNodes(node) : List.of();
        if ("direct".equals(route)) System.out.println("B1 direct route over " + targets.size() + " consumer nodes");
        AtomicLong rr = new AtomicLong();
        byte[] body = new byte[payload];
        new java.util.Random(42).nextBytes(body);

        // Fail fast if no consumer is reachable.
        var probe = new java.util.concurrent.CompletableFuture<EventBusMessage>();
        requestEcho(bus, body, probe::complete);
        EventBusMessage first = probe.get(30, TimeUnit.SECONDS);
        if (!first.succeeded()) throw new IllegalStateException("Probe request failed", first.cause());
        if (requiredWorker != null && !fromWorker(requiredWorker, first)) {
            throw new IllegalStateException("Unexpected B1 pair probe responder");
        }
        if (verifyEcho && !matchesEcho(first, body)) {
            throw new IllegalStateException("Probe reply body differs from the request");
        }

        Recorder recorder = new Recorder(3);
        LongAdder failed = new LongAdder();
        LongAdder echoMismatches = new LongAdder();
        LongAdder requestsSent = new LongAdder();
        LongAdder responsesReceived = new LongAdder();
        LongAdder responseFailures = new LongAdder();
        LongAdder droppedRequests = new LongAdder();
        Map<String, LongAdder> perNode = new ConcurrentHashMap<>();
        Map<String, LongAdder> errors = new ConcurrentHashMap<>();
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong outstanding = new AtomicLong();
        long sampleStart = System.nanoTime() + TimeUnit.SECONDS.toNanos(warmupS);
        long sampleDuration = TimeUnit.SECONDS.toNanos(durationS);

        final class Sender {
            void send(long intendedNanos) {
                requestsSent.increment();
                outstanding.incrementAndGet();
                Handler<EventBusMessage> onReply = reply -> {
                    long now = System.nanoTime();
                    boolean mismatch = verifyEcho && reply.succeeded() && !matchesEcho(reply, body);
                    if (mismatch) echoMismatches.increment();
                    boolean unexpected = requiredWorker != null && !fromWorker(requiredWorker, reply);
                    boolean responseFailed = !reply.succeeded() || mismatch || unexpected;
                    if (requiredWorker != null && responseFailed) running.set(false);
                    if (responseFailed) responseFailures.increment();
                    if (inSample(now, sampleStart, sampleDuration)) {
                        if (!responseFailed) {
                            recorder.recordValue(Math.max(1, now - intendedNanos));
                            String n = reply.getNodeId();
                            if (n != null) perNode.computeIfAbsent(n, k -> new LongAdder()).increment();
                        } else {
                            failed.increment();
                            String cause = unexpected ? "unexpected B1 pair responder" : mismatch ? "echo payload mismatch"
                                    : reply.cause() == null ? "unknown" : String.valueOf(reply.cause().getMessage());
                            errors.computeIfAbsent(cause.length() > 120 ? cause.substring(0, 120) : cause,
                                    k -> new LongAdder()).increment();
                        }
                    }
                    responsesReceived.increment();
                    try {
                        if (rate == 0 && !localClosedLoop && running.get()) send(System.nanoTime());
                    } finally {
                        outstanding.decrementAndGet();
                    }
                };
                if (targets.isEmpty()) {
                    requestEcho(bus, body, onReply);
                } else {
                    // Same remote path EventBus.request takes after it has chosen a node, without the per-request lookup.
                    ClusterNode target = targets.get((int) (rr.getAndIncrement() % targets.size()));
                    Buffer payloadBuffer = Buffer.buffer(body);
                    EventBusMessage msg;
                    try {
                        msg = new EventBusMessage(payloadBuffer).setTopic(ECHO);
                    } finally {
                        payloadBuffer.release();
                    }
                    msg.setNodeId(node.app.getId());
                    node.app.cluster().getCommunicationSpi().send(target,
                            msg.setCode(TcpMessageCode.TCP_COM_EVENT_BUS_REQUEST), timeoutMs, r -> onReply.handle(
                                    r instanceof EventBusMessage e ? e : new EventBusMessage(r.cause() == null
                                            ? new IllegalStateException("send failed") : r.cause())));
                }
            }
        }
        Sender sender = new Sender();

        Thread pacer = null;
        if (localClosedLoop) {
            // Local replies can complete inline. Send from a separate loop instead of recursing in the callback.
            pacer = Thread.ofPlatform().name("b1-local-pacer").start(() -> {
                while (running.get()) {
                    if (outstanding.get() < inflight) {
                        sender.send(System.nanoTime());
                    } else {
                        java.util.concurrent.locks.LockSupport.parkNanos(1000);
                    }
                }
            });
        } else if (rate == 0) {
            for (int i = 0; i < inflight; i++) sender.send(System.nanoTime());
        } else {
            pacer = Thread.ofPlatform().name("b1-pacer").start(() -> {
                long interval = 1_000_000_000L / rate;
                long next = System.nanoTime();
                while (running.get()) {
                    long now = System.nanoTime();
                    while (next <= now && running.get()) {
                        if (outstanding.get() < inflight) {
                            sender.send(next);
                        } else {
                            droppedRequests.increment();
                            if (inSample(now, sampleStart, sampleDuration)) {
                                failed.increment();
                                errors.computeIfAbsent("dropped: inflight cap reached", k -> new LongAdder()).increment();
                            }
                        }
                        next += interval;
                    }
                    java.util.concurrent.locks.LockSupport.parkNanos(Math.max(1000, next - System.nanoTime()));
                }
            });
        }

        Histogram total = new Histogram(3);
        try {
            System.out.printf("B1 warmup %ds...%n", warmupS);
            for (int s = 1; s <= durationS; s++) {
                long remaining = sampleStart + TimeUnit.SECONDS.toNanos(s) - System.nanoTime();
                if (remaining > 0) TimeUnit.NANOSECONDS.sleep(remaining);
                Histogram h = recorder.getIntervalHistogram();
                total.add(h);
                System.out.printf("  t=%3ds  %,10d req/s  p50=%8.1fus  p99=%8.1fus%n", s, h.getTotalCount(),
                        h.getValueAtPercentile(50) / 1000.0, h.getValueAtPercentile(99) / 1000.0);
            }
        } finally {
            running.set(false);
            if (pacer != null) pacer.join();
        }
        drain(outstanding, 30);
        if (requestsSent.sum() != responsesReceived.sum()) {
            throw new IllegalStateException("B1 request and response counts differ after draining");
        }
        total.add(recorder.getIntervalHistogram());
        double seconds = sampleDuration / 1e9;

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", rate == 0 ? "closed-loop" : "open-loop");
        m.put("route", route);
        m.put("verifyEcho", verifyEcho);
        m.put("echoMismatches", echoMismatches.sum());
        m.put("requestsSent", requestsSent.sum());
        m.put("responsesReceived", responsesReceived.sum());
        m.put("responseFailures", responseFailures.sum());
        m.put("droppedRequests", droppedRequests.sum());
        m.put("elapsedSeconds", seconds);
        m.put("succeeded", total.getTotalCount());
        m.put("failed", failed.sum());
        m.put("throughputPerSecond", total.getTotalCount() / seconds);
        m.put("latency", Report.latency(total));
        Map<String, Object> dist = new LinkedHashMap<>();
        perNode.forEach((k, v) -> dist.put(k, v.sum()));
        m.put("repliesPerNode", dist);
        Map<String, Object> errs = new LinkedHashMap<>();
        errors.forEach((k, v) -> errs.put(k, v.sum()));
        m.put("errors", errs);
        return m;
    }

    private static boolean fromWorker(ClusterNode worker, EventBusMessage reply) {
        return worker.id().equals(reply.getNodeId()) && reply.getSocket() != null
                && reply.getSocket() == worker.getComSocket() && reply.getSocket().isActive();
    }

    private static boolean inSample(long time, long start, long duration) {
        long elapsed = time - start;
        return elapsed >= 0 && elapsed < duration;
    }

    private static void requestEcho(EventBus bus, byte[] body, Handler<EventBusMessage> onReply) {
        Buffer payload = Buffer.buffer(body);
        try {
            bus.requestNoneQueue(ECHO, payload, onReply);
        } finally {
            payload.release();
        }
    }

    private static boolean matchesEcho(EventBusMessage reply, byte[] expected) {
        Buffer actual = reply.getMessageBody();
        if (actual == null) return false;
        try {
            return Arrays.equals(expected, actual.getBytes());
        } finally {
            actual.release();
        }
    }

    /** Members that answer the explore call for the echo topic, i.e. the workers. */
    static List<ClusterNode> consumerNodes(Node node) throws Exception {
        List<ClusterNode> found = new ArrayList<>();
        for (ClusterNode n : node.app.cluster().getRemoteNodes()) {
            ClusterNode hit = Node.await(node.app.eventBus().exploreRemoteConsumer(n, ECHO), 30);
            if (hit != null) found.add(hit);
        }
        if (found.isEmpty()) throw new IllegalStateException("No member serves " + ECHO);
        return found;
    }

    private static void drain(AtomicLong outstanding, int seconds) throws InterruptedException {
        long start = System.nanoTime();
        long duration = TimeUnit.SECONDS.toNanos(seconds);
        while (outstanding.get() > 0 && System.nanoTime() - start < duration) Thread.sleep(50);
        if (outstanding.get() != 0) {
            throw new IllegalStateException("B1 requests did not drain: " + outstanding.get());
        }
    }
}
