package com.approok.bench;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

import org.HdrHistogram.Histogram;

import com.approok.core.buffer.Buffer;
import com.approok.core.eventbus.EventBus;

/**
 * B3: method-level scaling with a synthetic e-Defter trial balance (mizan).
 *
 * <p>{@code mizan-gen} writes deterministic, balanced journal lines as CSV chunks on a shared
 * directory. Every worker registers the same method, {@code bench.b3.mizan.chunk}, and runs it
 * on {@code --parallel} threads. The driver sends one request per chunk, merges the partial sums
 * and rolls them up to the three account levels (120 / 120.01 / 120.01.0042). The SHA-256 of the
 * sorted result must match the single-process reference and the PostgreSQL baseline.
 */
final class B3Mizan {
    static final String METHOD = "bench.b3.mizan.chunk";

    /** Main accounts of the Turkish uniform chart of accounts with rough usage weights. */
    private static final String[] MAIN = {"100", "101", "102", "103", "108", "120", "121", "126", "131", "136",
            "153", "159", "190", "191", "195", "252", "253", "254", "255", "257", "300", "320", "321", "331",
            "335", "336", "340", "360", "361", "368", "381", "391", "500", "570", "580", "600", "601", "602",
            "610", "611", "620", "621", "622", "630", "631", "632", "642", "644", "646", "649", "653", "654",
            "656", "659", "660", "661", "689", "690", "691", "692", "770", "780"};

    private B3Mizan() {
    }

    // ---------------------------------------------------------------- data generation

    static Map<String, Object> generate(Args a) throws Exception {
        Path out = Path.of(a.str("data"));
        int customers = a.integer("customers", 20);
        long rowsPerCustomer = a.lng("rows-per-customer", 200_000);
        int chunkRows = a.integer("chunk-rows", 50_000);
        long seed = a.lng("seed", 20261209L);
        int subAccounts = a.integer("sub-accounts", 40);
        String dist = a.str("size-dist", "uniform"); // uniform | pareto
        int threads = a.integer("threads", Runtime.getRuntime().availableProcessors());
        Files.createDirectories(out);

        long[] sizes = new long[customers];
        SplittableRandom sr = new SplittableRandom(seed);
        for (int c = 0; c < customers; c++) {
            if ("pareto".equals(dist)) {
                // alpha 1.5 Pareto, scaled so the mean is rowsPerCustomer; a few very large ledgers.
                double u = 1.0 - sr.nextDouble();
                sizes[c] = Math.max(chunkRows / 10, (long) (rowsPerCustomer / 3.0 * Math.pow(u, -1 / 1.5)));
            } else {
                sizes[c] = rowsPerCustomer;
            }
        }

        List<Map<String, Object>> chunks = java.util.Collections.synchronizedList(new ArrayList<>());
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        List<java.util.concurrent.Future<?>> jobs = new ArrayList<>();
        AtomicLong totalRows = new AtomicLong();
        for (int c = 0; c < customers; c++) {
            final int customer = c;
            jobs.add(pool.submit(() -> {
                writeCustomer(out, customer, sizes[customer], chunkRows, seed, subAccounts, chunks);
                totalRows.addAndGet(sizes[customer]);
                return null;
            }));
        }
        for (var j : jobs) j.get();
        pool.shutdown();
        chunks.sort((x, y) -> ((String) x.get("path")).compareTo((String) y.get("path")));

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("generator", "approok-bench mizan-gen v1");
        manifest.put("params", Report.params(a.used()));
        manifest.put("customers", customers);
        manifest.put("rows", totalRows.get());
        manifest.put("chunks", chunks);
        Files.writeString(out.resolve("manifest.json"), Report.JSON.writeValueAsString(manifest));
        System.out.printf("Wrote %,d rows in %,d chunks for %d customers to %s%n", totalRows.get(), chunks.size(),
                customers, out.toAbsolutePath());
        return manifest;
    }

    /**
     * Balanced journal entries of 2-4 lines. Line count of a customer is exact; the last entry is
     * cut to fit and closed with a balancing line so every customer's mizan balances.
     */
    private static void writeCustomer(Path out, int customer, long rows, int chunkRows, long seed, int subAccounts,
            List<Map<String, Object>> chunks) throws Exception {
        SplittableRandom r = new SplittableRandom(seed * 1_000_003L + customer);
        Path dir = out.resolve(String.format("c%06d", customer));
        Files.createDirectories(dir);
        long written = 0;
        long entry = 0;
        int part = 0;
        StringBuilder sb = new StringBuilder(128);
        while (written < rows) {
            long partRows = Math.min(chunkRows, rows - written);
            String rel = String.format("c%06d/part-%05d.csv", customer, part);
            try (BufferedWriter w = Files.newBufferedWriter(out.resolve(rel), StandardCharsets.UTF_8)) {
                long inPart = 0;
                while (inPart < partRows) {
                    entry++;
                    int lines = (int) Math.min(2 + r.nextInt(3), partRows - inPart);
                    int day = 1 + r.nextInt(28);
                    long balance = 0;
                    for (int l = 0; l < lines; l++) {
                        String account = account(r, subAccounts);
                        long debit = 0;
                        long credit = 0;
                        if (l == lines - 1) {
                            if (balance > 0) credit = balance; else debit = -balance;
                        } else {
                            long amount = 100 + (long) (Math.exp(r.nextDouble() * 14)); // kurus, heavy tail
                            if (r.nextBoolean()) { debit = amount; balance += amount; }
                            else { credit = amount; balance -= amount; }
                        }
                        sb.setLength(0);
                        sb.append(customer).append(',').append(entry).append(',').append(l + 1).append(",2026-11-")
                                .append(day < 10 ? "0" : "").append(day).append(',').append(account).append(',')
                                .append(debit).append(',').append(credit).append('\n');
                        w.write(sb.toString());
                    }
                    inPart += lines;
                }
            }
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("customer", customer);
            c.put("path", rel);
            c.put("rows", partRows);
            chunks.add(c);
            written += partRows;
            part++;
        }
    }

    private static String account(SplittableRandom r, int subAccounts) {
        // Skewed choice: low indexes (cash, banks, receivables, payables, sales) are more common.
        int i = (int) Math.min(MAIN.length - 1, Math.abs(r.nextGaussian()) * MAIN.length / 2.5);
        int sub = 1 + r.nextInt(Math.max(1, subAccounts / 10));
        int leaf = 1 + r.nextInt(subAccounts);
        return MAIN[i] + "." + (sub < 10 ? "0" : "") + sub + "." + String.format("%04d", leaf);
    }

    // ---------------------------------------------------------------- the method

    /** Sums debit and credit per leaf account for one chunk. */
    static Map<String, long[]> aggregateChunk(Path file) throws Exception {
        Map<String, long[]> sums = new HashMap<>(512);
        try (BufferedReader rd = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String line;
            while ((line = rd.readLine()) != null) {
                int p1 = line.indexOf(',');
                int p2 = line.indexOf(',', p1 + 1);
                int p3 = line.indexOf(',', p2 + 1);
                int p4 = line.indexOf(',', p3 + 1);
                int p5 = line.indexOf(',', p4 + 1);
                int p6 = line.indexOf(',', p5 + 1);
                String account = line.substring(p4 + 1, p5);
                long debit = Long.parseLong(line, p5 + 1, p6, 10);
                long credit = Long.parseLong(line, p6 + 1, line.length(), 10);
                long[] s = sums.computeIfAbsent(account, k -> new long[3]);
                s[0] += debit;
                s[1] += credit;
                s[2]++;
            }
        }
        return sums;
    }

    static String encode(Map<String, long[]> sums) {
        StringBuilder sb = new StringBuilder(sums.size() * 32);
        sums.forEach((k, v) -> sb.append(k).append(',').append(v[0]).append(',').append(v[1]).append(',').append(v[2]).append('\n'));
        return sb.toString();
    }

    static long decodeInto(String body, Map<String, long[]> into) {
        long rows = 0;
        int pos = 0;
        while (pos < body.length()) {
            int nl = body.indexOf('\n', pos);
            int p1 = body.indexOf(',', pos);
            int p2 = body.indexOf(',', p1 + 1);
            int p3 = body.indexOf(',', p2 + 1);
            String k = body.substring(pos, p1);
            long[] s = into.computeIfAbsent(k, x -> new long[3]);
            s[0] += Long.parseLong(body, p1 + 1, p2, 10);
            s[1] += Long.parseLong(body, p2 + 1, p3, 10);
            long n = Long.parseLong(body, p3 + 1, nl, 10);
            s[2] += n;
            rows += n;
            pos = nl + 1;
        }
        return rows;
    }

    /** Registers the method; {@code --parallel} threads per node run chunks concurrently. */
    static ExecutorService registerWorker(EventBus bus, Args a) {
        Path data = Path.of(a.str("data"));
        int parallel = a.integer("parallel", Runtime.getRuntime().availableProcessors());
        ExecutorService pool = Executors.newFixedThreadPool(parallel, Thread.ofPlatform().name("mizan-", 0).factory());
        bus.consumer(METHOD, m -> {
            String rel = new String(m.getMessageBody().getBytes(), StandardCharsets.UTF_8);
            pool.execute(() -> {
                try {
                    m.replySuccess(Buffer.buffer(encode(aggregateChunk(data.resolve(rel))), StandardCharsets.UTF_8));
                } catch (Throwable t) {
                    m.replyFail(t);
                }
            });
        });
        return pool;
    }

    // ---------------------------------------------------------------- driver

    @SuppressWarnings("unchecked")
    static Map<String, Object> drive(Node node, Args a) throws Exception {
        Path data = Path.of(a.str("data"));
        int inflight = a.integer("inflight", 256);
        String outputCsv = a.str("output", "");
        Map<String, Object> manifest = Report.JSON.readValue(data.resolve("manifest.json").toFile(), Map.class);
        List<Map<String, Object>> chunks = (List<Map<String, Object>>) manifest.get("chunks");
        EventBus bus = node.app.eventBus();

        Map<Integer, Map<String, long[]>> perCustomer = new ConcurrentHashMap<>();
        Map<String, LongAdder> perNode = new ConcurrentHashMap<>();
        Histogram chunkLatency = new Histogram(3);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicLong rows = new AtomicLong();
        Semaphore window = new Semaphore(inflight);
        CountDownLatch done = new CountDownLatch(chunks.size());

        long start = System.nanoTime();
        for (Map<String, Object> c : chunks) {
            window.acquire();
            if (failure.get() != null) break;
            int customer = ((Number) c.get("customer")).intValue();
            String rel = (String) c.get("path");
            long sent = System.nanoTime();
            bus.requestNoneQueue(METHOD, Buffer.buffer(rel.getBytes(StandardCharsets.UTF_8)), reply -> {
                try {
                    if (!reply.succeeded()) {
                        failure.compareAndSet(null, reply.cause() == null ? new IllegalStateException("failed " + rel) : reply.cause());
                        return;
                    }
                    synchronized (chunkLatency) {
                        chunkLatency.recordValue(Math.max(1, System.nanoTime() - sent));
                    }
                    String n = reply.getNodeId();
                    if (n != null) perNode.computeIfAbsent(n, k -> new LongAdder()).increment();
                    Map<String, long[]> target = perCustomer.computeIfAbsent(customer, k -> new HashMap<>());
                    String body = new String(reply.getMessageBody().getBytes(), StandardCharsets.UTF_8);
                    synchronized (target) {
                        rows.addAndGet(decodeInto(body, target));
                    }
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                } finally {
                    window.release();
                    done.countDown();
                }
            });
        }
        if (failure.get() == null) done.await(24, TimeUnit.HOURS);
        long elapsed = System.nanoTime() - start;
        if (failure.get() != null) throw new IllegalStateException("Chunk failed", failure.get());

        long expectedRows = ((Number) manifest.get("rows")).longValue();
        if (rows.get() != expectedRows) {
            throw new IllegalStateException("Row count mismatch: " + rows.get() + " vs manifest " + expectedRows);
        }
        Summary s = summarize(perCustomer, outputCsv.isEmpty() ? null : Path.of(outputCsv));

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", rows.get());
        m.put("chunks", chunks.size());
        m.put("customers", perCustomer.size());
        m.put("elapsedSeconds", elapsed / 1e9);
        m.put("rowsPerSecond", rows.get() / (elapsed / 1e9));
        m.put("chunkLatency", Report.latency(chunkLatency));
        Map<String, Object> dist = new TreeMap<>();
        perNode.forEach((k, v) -> dist.put(k, v.sum()));
        m.put("chunksPerNode", dist);
        m.put("allCustomersBalanced", s.balanced);
        m.put("mizanLines", s.lines);
        m.put("mizanSha256", s.sha256);
        return m;
    }

    // ---------------------------------------------------------------- reference and checksum

    /** Single-process reference: same method, run serially over every chunk. */
    @SuppressWarnings("unchecked")
    static Map<String, Object> reference(Args a) throws Exception {
        Path data = Path.of(a.str("data"));
        String outputCsv = a.str("output", "");
        Map<String, Object> manifest = Report.JSON.readValue(data.resolve("manifest.json").toFile(), Map.class);
        List<Map<String, Object>> chunks = (List<Map<String, Object>>) manifest.get("chunks");
        Map<Integer, Map<String, long[]>> perCustomer = new HashMap<>();
        long rows = 0;
        long start = System.nanoTime();
        for (Map<String, Object> c : chunks) {
            int customer = ((Number) c.get("customer")).intValue();
            rows += decodeInto(encode(aggregateChunk(data.resolve((String) c.get("path")))),
                    perCustomer.computeIfAbsent(customer, k -> new HashMap<>()));
        }
        long elapsed = System.nanoTime() - start;
        Summary s = summarize(perCustomer, outputCsv.isEmpty() ? null : Path.of(outputCsv));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("rows", rows);
        m.put("elapsedSeconds", elapsed / 1e9);
        m.put("rowsPerSecond", rows / (elapsed / 1e9));
        m.put("allCustomersBalanced", s.balanced);
        m.put("mizanLines", s.lines);
        m.put("mizanSha256", s.sha256);
        return m;
    }

    /** Checksums an external result CSV ({@code customer,account,debit,credit}, any order, optional header). */
    static Map<String, Object> checksum(Args a) throws Exception {
        List<String> lines = new ArrayList<>();
        for (String l : Files.readAllLines(Path.of(a.str("csv")))) {
            String t = l.trim();
            if (t.isEmpty() || t.startsWith("customer")) continue;
            String[] f = t.split(",");
            lines.add(Integer.parseInt(f[0].trim()) + "," + f[1].trim() + "," + Long.parseLong(f[2].trim()) + ","
                    + Long.parseLong(f[3].trim()));
        }
        java.util.Collections.sort(lines);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mizanLines", lines.size());
        m.put("mizanSha256", sha256(lines));
        return m;
    }

    private record Summary(boolean balanced, int lines, String sha256) {
    }

    private static Summary summarize(Map<Integer, Map<String, long[]>> perCustomer, Path output) throws Exception {
        List<String> lines = new ArrayList<>();
        boolean balanced = true;
        for (var e : perCustomer.entrySet()) {
            Map<String, long[]> levels = new HashMap<>();
            long d = 0;
            long c = 0;
            for (var acc : e.getValue().entrySet()) {
                String code = acc.getKey();
                long[] v = acc.getValue();
                d += v[0];
                c += v[1];
                int dot1 = code.indexOf('.');
                int dot2 = code.indexOf('.', dot1 + 1);
                for (String level : new String[] {code.substring(0, dot1), code.substring(0, dot2), code}) {
                    long[] t = levels.computeIfAbsent(level, k -> new long[2]);
                    t[0] += v[0];
                    t[1] += v[1];
                }
            }
            if (d != c) balanced = false;
            for (var l : levels.entrySet()) {
                lines.add(e.getKey() + "," + l.getKey() + "," + l.getValue()[0] + "," + l.getValue()[1]);
            }
        }
        java.util.Collections.sort(lines);
        if (output != null) Files.write(output, lines, StandardCharsets.UTF_8);
        return new Summary(balanced, lines.size(), sha256(lines));
    }

    private static String sha256(List<String> sortedLines) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        for (String l : sortedLines) {
            md.update(l.getBytes(StandardCharsets.UTF_8));
            md.update((byte) '\n');
        }
        return HexFormat.of().formatHex(md.digest());
    }
}
