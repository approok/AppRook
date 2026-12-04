package com.approok.web.app;

import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import com.approok.core.json.*;
import static org.junit.jupiter.api.Assertions.*;

/** Bounded concurrent traffic with correctness checks during membership/catalog changes. */
final class ClusterTraffic implements AutoCloseable {
    private final ExecutorService workers = Executors.newFixedThreadPool(24);
    private final AtomicBoolean running = new AtomicBoolean(true);
    private final List<Future<?>> jobs = new ArrayList<>();
    private final ConcurrentLinkedQueue<Long> latencies = new ConcurrentLinkedQueue<>();
    private final ConcurrentLinkedQueue<String> failures = new ConcurrentLinkedQueue<>();
    private final ConcurrentMap<Integer, LongAdder> statuses = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, LongAdder> targets = new ConcurrentHashMap<>();
    private final ClusterProcessTestSupport cluster;
    private final ClusterProcessTestSupport.Node gateway;
    private final JsonObject before;
    private final long started = System.nanoTime();
    private int maxConnections, maxWaiters;

    ClusterTraffic(ClusterProcessTestSupport cluster, ClusterProcessTestSupport.Node gateway) throws Exception {
        this.cluster = cluster; this.gateway = gateway; before = gateway.stats(true);
        for (int i = 0; i < 24; i++) {
            int operation = i % 3;
            jobs.add(workers.submit(() -> {
                String method = operation == 2 ? "POST" : "GET";
                String path = switch (operation) { case 0 -> "/shop/common"; case 1 -> "/shop/payments"; default -> "/shop/orders"; };
                while (running.get()) {
                    long begin = System.nanoTime();
                    try {
                        var response = cluster.request(gateway, method, path);
                        statuses.computeIfAbsent(response.statusCode(), ignored -> new LongAdder()).increment();
                        if (response.statusCode() == 200) {
                            String[] parts = response.body().split("\\|", -1);
                            boolean correctNode = parts.length == 3 && (operation == 0
                                    ? Set.of("orders", "orders-restarted", "payments").contains(parts[0]) : parts[0].equals("payments"));
                            if (!correctNode || !parts[1].equals(method) || !parts[2].equals(path)) failures.add("Wrong target: " + response.body());
                            else targets.computeIfAbsent(parts[0], ignored -> new LongAdder()).increment();
                        } else if (response.statusCode() != 502 && response.statusCode() != 503) failures.add("Unexpected status: " + response.statusCode());
                    } catch (Exception error) { failures.add(error.toString()); }
                    latencies.add(TimeUnit.NANOSECONDS.toMicros(System.nanoTime() - begin));
                    try { Thread.sleep(5); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); return; }
                }
            }));
        }
    }
    long completed() { return statuses.values().stream().mapToLong(LongAdder::sum).sum(); }
    void sample() throws Exception {
        JsonArray pools = gateway.stats(false).getJsonArray("pools");
        int connections = 0, waiters = 0;
        for (int i = 0; i < pools.size(); i++) {
            JsonObject pool = pools.getJsonObject(i);
            assertTrue(pool.getInteger("connections") <= 16, pool.encode());
            assertTrue(pool.getInteger("waiters") <= 64, pool.encode());
            connections += pool.getInteger("connections"); waiters += pool.getInteger("waiters");
        }
        assertTrue(connections <= 32); assertTrue(waiters <= 128);
        maxConnections = Math.max(maxConnections, connections); maxWaiters = Math.max(maxWaiters, waiters);
    }
    @Override public void close() throws Exception {
        running.set(false);
        try { for (Future<?> job : jobs) job.get(10, TimeUnit.SECONDS); }
        finally { workers.shutdownNow(); }
        double elapsed = (System.nanoTime() - started) / 1_000_000_000d;
        ClusterProcessTestSupport.await(() -> {
            JsonArray pools = gateway.stats(false).getJsonArray("pools");
            for (int i = 0; i < pools.size(); i++) {
                JsonObject p = pools.getJsonObject(i);
                if (p.getInteger("connections") != 0 || p.getInteger("waiters") != 0 || p.getInteger("pending") != 0) return false;
            }
            return true;
        }, 10, "Pool did not drain and evict idle connections after traffic stopped");
        JsonObject after = gateway.stats(true);
        List<Long> sorted = latencies.stream().sorted().toList();
        JsonObject codes = new JsonObject(), nodes = new JsonObject();
        statuses.forEach((k, v) -> codes.put(k.toString(), v.sum())); targets.forEach((k, v) -> nodes.put(k, v.sum()));
        JsonObject report = new JsonObject().put("concurrency", 24).put("seconds", elapsed).put("requests", completed())
                .put("requestsPerSecond", completed() / elapsed).put("statusCodes", codes).put("targets", nodes)
                .put("p50Millis", percentile(sorted, .50)).put("p95Millis", percentile(sorted, .95)).put("p99Millis", percentile(sorted, .99))
                .put("maxSampledConnections", maxConnections).put("maxSampledWaiters", maxWaiters)
                .put("before", before).put("after", after).put("failures", new JsonArray(new ArrayList<>(failures)));
        Files.writeString(cluster.output.resolve("load-report.json"), report.encode());
        System.out.println("Cluster load report: " + report.encode());
        assertTrue(failures.isEmpty(), () -> failures.stream().limit(10).toList().toString());
        assertTrue(completed() > 500, "Insufficient load sample");
        long errors = statuses.entrySet().stream().filter(e -> e.getKey() != 200).mapToLong(e -> e.getValue().sum()).sum();
        // Killing a process can interrupt an already-forwarded request. It must remain bounded.
        assertTrue(errors <= 32, "Too many transient failures: " + errors);
        assertTrue(targets.keySet().containsAll(Set.of("orders", "payments", "orders-restarted")), nodes.encode());
    }
    private static double percentile(List<Long> values, double percentile) {
        return values.isEmpty() ? 0 : values.get(Math.min(values.size() - 1, (int) (values.size() * percentile))) / 1000d;
    }
}
