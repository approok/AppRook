package com.approok.bench;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

import org.HdrHistogram.Histogram;

import com.approok.core.app.SecurityProfile;

/**
 * Command-line entry point. Roles:
 * <pre>
 *   discovery            HTTP discovery server (one per cluster)
 *   worker               cluster member serving the B1 echo and B3 mizan methods
 *   driver b1|b3         cluster member that generates load and writes a result file
 *   check-b1-pair         validates the two-member B1 input without deploying either member
 *   b1-pair               authenticated loopback worker or driver using TCP Discovery
 *   mizan-gen            writes the synthetic e-Defter data set (shared directory)
 *   mizan-reference      single-process reference run of the same method
 *   mizan-checksum       checksums an external result (e.g. the PostgreSQL baseline)
 *   merge                combines B1 result files from parallel drivers
 * </pre>
 */
public final class Bench {
    private Bench() {
    }

    public static void main(String[] argv) throws Exception {
        if (argv.length == 0) {
            usage();
            return;
        }
        int code = 0;
        try {
            code = run(argv);
        } catch (Exception e) {
            e.printStackTrace(System.err);
            code = 1;
        }
        // Netty and discovery threads can outlive the runtime; exit explicitly.
        System.exit(code);
    }

    private static int run(String[] argv) throws Exception {
        switch (argv[0]) {
            case "check-b1-pair" -> B1Pair.main(java.util.Arrays.copyOfRange(argv, 1, argv.length));
            case "b1-pair" -> B1PairRun.run(argv);
            case "discovery" -> {
                Args a = new Args(argv, 1);
                try (Node n = Node.create(a, "discovery", true)) {
                    a.rejectUnknown();
                    n.deploy();
                    if (!n.isActiveDiscoveryServer()) throw new IllegalStateException("Discovery server did not start");
                    System.out.println("DISCOVERY READY " + Node.discoveryUrl(a));
                    Thread.currentThread().join();
                }
            }
            case "worker" -> {
                Args a = new Args(argv, 1);
                try (Node n = Node.create(a, "worker", false)) {
                    String data = a.str("data", "");
                    n.deploy();
                    B1EventBus.registerWorker(n.app.eventBus(), a);
                    ExecutorService pool = data.isEmpty() ? null : B3Mizan.registerWorker(n.app.eventBus(), a);
                    a.rejectUnknown();
                    System.out.println("WORKER READY " + n.name + (pool == null ? " (B1 only)" : " (B1, B3)"));
                    Thread.currentThread().join();
                }
            }
            case "driver" -> {
                String bench = argv.length > 1 ? argv[1] : "";
                Args a = new Args(argv, 2);
                boolean local = "b1".equals(bench) && "local".equals(a.str("route", "lookup"));
                String out = a.str("results", "results");
                int expectWorkers = a.integer("expect-workers", local ? 0 : 1);
                if (local && expectWorkers != 0) {
                    throw new IllegalArgumentException("--route=local runs with zero remote workers");
                }
                try (Node n = local ? Node.createLocal(a) : Node.create(a, "driver", false)) {
                    n.deploy();
                    if (local) {
                        B1EventBus.registerWorker(n.app.eventBus(), a);
                    } else {
                        // Discovery + workers + this driver. Other parallel drivers may be present.
                        n.awaitMembers(expectWorkers + 2, 120_000);
                    }
                    int membersAtStart = n.memberCount();
                    Map<String, Object> metrics = switch (bench) {
                        case "b1" -> B1EventBus.drive(n, a);
                        case "b3" -> B3Mizan.drive(n, a);
                        default -> throw new IllegalArgumentException("driver b1|b3");
                    };
                    a.rejectUnknown();
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("benchmark", bench);
                    result.put("driver", n.name);
                    result.put("clusterMembersAtStart", membersAtStart);
                    result.put("params", Report.params(a.used()));
                    result.put("environment", Report.environment());
                    if ("b1".equals(bench)) {
                        result.put("securityProfile", SecurityProfile.forDeployment(n.app).name());
                    }
                    result.put("metrics", metrics);
                    Path p = Report.write(out, bench, result);
                    printSummary(bench, metrics);
                    System.out.println("RESULT " + p.toAbsolutePath());
                }
            }
            case "mizan-gen" -> {
                Args a = new Args(argv, 1);
                B3Mizan.generate(a);
                a.rejectUnknown();
            }
            case "mizan-reference" -> {
                Args a = new Args(argv, 1);
                Map<String, Object> m = B3Mizan.reference(a);
                String out = a.str("results", "results");
                a.rejectUnknown();
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("benchmark", "b3-reference");
                result.put("params", Report.params(a.used()));
                result.put("environment", Report.environment());
                result.put("metrics", m);
                System.out.println(Report.JSON.writeValueAsString(m));
                System.out.println("RESULT " + Report.write(out, "b3-reference", result).toAbsolutePath());
            }
            case "mizan-checksum" -> {
                Args a = new Args(argv, 1);
                Map<String, Object> m = B3Mizan.checksum(a);
                a.rejectUnknown();
                System.out.println(Report.JSON.writeValueAsString(m));
            }
            case "merge" -> merge(argv);
            default -> {
                usage();
                return 2;
            }
        }
        return 0;
    }

    @SuppressWarnings("unchecked")
    private static void merge(String[] argv) throws Exception {
        Histogram all = new Histogram(3);
        double throughput = 0;
        long ok = 0;
        long failed = 0;
        List<String> files = new ArrayList<>();
        for (int i = 1; i < argv.length; i++) {
            Map<String, Object> r = Report.JSON.readValue(Files.readString(Path.of(argv[i])), Map.class);
            Map<String, Object> m = (Map<String, Object>) r.get("metrics");
            throughput += ((Number) m.get("throughputPerSecond")).doubleValue();
            ok += ((Number) m.get("succeeded")).longValue();
            failed += ((Number) m.get("failed")).longValue();
            all.add(Report.decode((String) ((Map<String, Object>) m.get("latency")).get("histogramNanosBase64")));
            files.add(argv[i]);
        }
        Map<String, Object> merged = new LinkedHashMap<>();
        merged.put("benchmark", "b1-merged");
        merged.put("sources", files);
        merged.put("drivers", files.size());
        merged.put("throughputPerSecond", throughput);
        merged.put("succeeded", ok);
        merged.put("failed", failed);
        merged.put("latency", Report.latency(all));
        System.out.println(Report.JSON.writeValueAsString(merged));
    }

    @SuppressWarnings("unchecked")
    private static void printSummary(String bench, Map<String, Object> m) {
        if ("b1".equals(bench)) {
            var l = (Map<String, Object>) m.get("latency");
            System.out.printf("B1 %s: %,.0f req/s, p50 %.1f us, p99 %.1f us, p99.9 %.1f us, failed %s%n", m.get("mode"),
                    m.get("throughputPerSecond"), l.get("p50"), l.get("p99"), l.get("p999"), m.get("failed"));
        } else {
            System.out.printf("B3: %,d rows in %.2f s (%,.0f rows/s), balanced=%s, sha256=%s%n", m.get("rows"),
                    m.get("elapsedSeconds"), m.get("rowsPerSecond"), m.get("allCustomersBalanced"), m.get("mizanSha256"));
            System.out.println("    chunks per node: " + m.get("chunksPerNode"));
        }
    }

    private static void usage() {
        System.out.println("""
                Usage: java -cp <classpath> com.approok.bench.Bench <role> [--key=value ...]
                  check-b1-pair <b1-pair.properties>  (offline validation only)
                  b1-pair worker|driver <b1-pair.properties> [results-directory]
                  discovery        --host --port --http-port
                  worker           --discovery=<url> --host --port [--data=<dir> --parallel=N] [--reply-bytes=N]
                  driver b1        --route=local|lookup|direct [--discovery=<url> --expect-workers=N] --verify-echo
                                   --payload-bytes --inflight --rate --warmup-s --duration-s
                  driver b3        --discovery=<url> --expect-workers=N --data=<dir> --inflight [--output=<csv>]
                  mizan-gen        --data=<dir> --customers --rows-per-customer --chunk-rows --sub-accounts --size-dist --seed
                  mizan-reference  --data=<dir> [--output=<csv>]
                  mizan-checksum   --csv=<file>
                  merge            <b1-result.json> ...
                See benchmarks/README.md.""");
    }
}
