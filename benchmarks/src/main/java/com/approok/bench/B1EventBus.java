package com.approok.bench;

import java.util.ArrayList;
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
 * B1: EventBus request/reply over the TCP mesh.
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
        Buffer fixedReply = replyBytes < 0 ? null : Buffer.buffer(new byte[replyBytes]);
        bus.consumer(ECHO, m -> {
            m.replySuccess(fixedReply != null ? fixedReply : m.getMessageBody());
        });
    }

    static Map<String, Object> drive(Node node, Args a) throws Exception {
        int payload = a.integer("payload-bytes", 256);
        int inflight = a.integer("inflight", 64);
        long rate = a.lng("rate", 0); // requests/s, 0 = closed loop
        int warmupS = a.integer("warmup-s", 10);
        int durationS = a.integer("duration-s", 30);
        String route = a.str("route", "lookup"); // lookup = public EventBus API, direct = cached target, mesh only
        int timeoutMs = a.integer("timeout-ms", 60_000);
        EventBus bus = node.app.eventBus();
        List<ClusterNode> targets = "direct".equals(route) ? consumerNodes(node) : List.of();
        if ("direct".equals(route)) System.out.println("B1 direct route over " + targets.size() + " consumer nodes");
        AtomicLong rr = new AtomicLong();
        byte[] body = new byte[payload];
        new java.util.Random(42).nextBytes(body);

        // Fail fast if no consumer is reachable.
        var probe = new java.util.concurrent.CompletableFuture<EventBusMessage>();
        bus.requestNoneQueue(ECHO, Buffer.buffer(body), probe::complete);
        EventBusMessage first = probe.get(30, TimeUnit.SECONDS);
        if (!first.succeeded()) throw new IllegalStateException("Probe request failed", first.cause());

        Recorder recorder = new Recorder(3);
        LongAdder ok = new LongAdder();
        LongAdder failed = new LongAdder();
        Map<String, LongAdder> perNode = new ConcurrentHashMap<>();
        Map<String, LongAdder> errors = new ConcurrentHashMap<>();
        AtomicBoolean running = new AtomicBoolean(true);
        AtomicLong outstanding = new AtomicLong();

        final class Sender {
            void send(long intendedNanos) {
                outstanding.incrementAndGet();
                Handler<EventBusMessage> onReply = reply -> {
                    long now = System.nanoTime();
                    outstanding.decrementAndGet();
                    if (reply.succeeded()) {
                        recorder.recordValue(Math.max(1, now - intendedNanos));
                        ok.increment();
                        String n = reply.getNodeId();
                        if (n != null) perNode.computeIfAbsent(n, k -> new LongAdder()).increment();
                    } else {
                        failed.increment();
                        String c = reply.cause() == null ? "unknown" : String.valueOf(reply.cause().getMessage());
                        errors.computeIfAbsent(c.length() > 120 ? c.substring(0, 120) : c, k -> new LongAdder()).increment();
                    }
                    if (rate == 0 && running.get()) send(System.nanoTime());
                };
                if (targets.isEmpty()) {
                    bus.requestNoneQueue(ECHO, Buffer.buffer(body), onReply);
                } else {
                    // Same remote path EventBus.request takes after it has chosen a node, without the per-request lookup.
                    ClusterNode target = targets.get((int) (rr.getAndIncrement() % targets.size()));
                    EventBusMessage msg = new EventBusMessage(Buffer.buffer(body)).setTopic(ECHO);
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
        if (rate == 0) {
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
                            failed.increment();
                            errors.computeIfAbsent("dropped: inflight cap reached", k -> new LongAdder()).increment();
                        }
                        next += interval;
                    }
                    java.util.concurrent.locks.LockSupport.parkNanos(Math.max(1000, next - System.nanoTime()));
                }
            });
        }

        System.out.printf("B1 warmup %ds...%n", warmupS);
        Thread.sleep(warmupS * 1000L);
        recorder.getIntervalHistogram();
        ok.reset();
        failed.reset();
        perNode.clear();
        errors.clear();

        Histogram total = new Histogram(3);
        long start = System.nanoTime();
        for (int s = 1; s <= durationS; s++) {
            Thread.sleep(1000);
            Histogram h = recorder.getIntervalHistogram();
            total.add(h);
            System.out.printf("  t=%3ds  %,10d req/s  p50=%8.1fus  p99=%8.1fus%n", s, h.getTotalCount(),
                    h.getValueAtPercentile(50) / 1000.0, h.getValueAtPercentile(99) / 1000.0);
        }
        long elapsed = System.nanoTime() - start;
        long okCount = ok.sum();
        long failCount = failed.sum();
        running.set(false);
        if (pacer != null) pacer.join();
        drain(outstanding, 30);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", rate == 0 ? "closed-loop" : "open-loop");
        m.put("route", route);
        m.put("elapsedSeconds", elapsed / 1e9);
        m.put("succeeded", okCount);
        m.put("failed", failCount);
        m.put("throughputPerSecond", okCount / (elapsed / 1e9));
        m.put("latency", Report.latency(total));
        Map<String, Object> dist = new LinkedHashMap<>();
        perNode.forEach((k, v) -> dist.put(k, v.sum()));
        m.put("repliesPerNode", dist);
        Map<String, Object> errs = new LinkedHashMap<>();
        errors.forEach((k, v) -> errs.put(k, v.sum()));
        m.put("errors", errs);
        return m;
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
        long end = System.currentTimeMillis() + seconds * 1000L;
        while (outstanding.get() > 0 && System.currentTimeMillis() < end) Thread.sleep(50);
    }
}
