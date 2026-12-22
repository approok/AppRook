package com.approok.bench;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Opt in with -Dtest=B1PairLoopbackIT. All key material stays in the test directory. */
class B1PairLoopbackIT {
    @TempDir Path work;

    @Test
    @Timeout(120)
    void twoProcessesExchangeAuthenticatedEchoes() throws Exception {
        Path inputs = inputs();
        var pair = B1Pair.read(inputs);
        Path driver = Files.createDirectory(work.resolve("driver"));
        Path worker = Files.createDirectory(work.resolve("worker"));
        var driverIdentity = identity(driver, pair.driver);
        var workerIdentity = identity(worker, pair.worker);
        trust(driver, workerIdentity);
        trust(worker, driverIdentity);
        assertThrows(IllegalArgumentException.class, () -> B1PairTls.load(pair, pair.worker, driver.toString()));

        Process serving = start("worker", inputs, worker);
        try {
            long deadline = System.nanoTime() + SECONDS.toNanos(30);
            while (!log("worker").contains("B1 PAIR LISTENING worker Production")) {
                if (!serving.isAlive() || System.nanoTime() >= deadline) throw new AssertionError(diagnostics());
                Thread.sleep(100);
            }
            Process driving = start("driver", inputs, driver);
            try {
                assertTrue(driving.waitFor(55, SECONDS), this::diagnostics);
                assertEquals(0, driving.exitValue(), this::diagnostics);
                assertTrue(serving.waitFor(20, SECONDS), this::diagnostics);
                assertEquals(0, serving.exitValue(), this::diagnostics);
            } finally {
                stop(driving);
            }
        } finally {
            stop(serving);
        }
        for (String role : new String[] {"driver", "worker"}) {
            assertTrue(log(role).contains("B1 PAIR LISTENING " + role + " Production"));
            assertTrue(log(role).contains("B1 PAIR VERIFIED " + role + " members=2 discovery=mTLS node=mTLS"));
        }
        assertTrue(log("worker").contains("B1 PAIR WORKER READY consumers=1"));
        Path result;
        try (var files = Files.list(work.resolve("results/local"))) {
            var reports = files.filter(p -> p.getFileName().toString().startsWith("b1-pair-")).toList();
            assertEquals(1, reports.size());
            result = reports.getFirst();
        }
        var json = Report.JSON.readTree(result.toFile());
        assertEquals(2, json.required("clusterMembersAtStart").intValue());
        assertEquals(2, json.required("clusterMembersAfterDrain").intValue());
        assertTrue(json.required("topologyChanges").isEmpty());
        var identities = json.required("pair");
        assertEquals(pair.worker.identityUri(), identities.required("workerIdentity").textValue());
        assertEquals(pair.driver.identityUri(), identities.required("driverIdentity").textValue());
        assertEquals(1, identities.required("remoteResponders").intValue());
        assertEquals("mTLS", identities.required("tcpDiscovery").textValue());
        assertEquals("mTLS", identities.required("nodeTcp").textValue());
        assertTrue(identities.required("discoveryProtocol").textValue().startsWith("TLS"));
        assertTrue(identities.required("nodeProtocol").textValue().startsWith("TLS"));
        var metrics = json.required("metrics");
        long successes = metrics.required("succeeded").longValue();
        assertTrue(successes > 0);
        assertEquals(1, metrics.required("repliesPerNode").size());
        assertEquals(successes, metrics.required("repliesPerNode").required(identities.get("workerId").textValue()).longValue());
        assertEquals(successes, metrics.required("latency").required("count").longValue());
        assertEquals(successes, Report.decode(metrics.get("latency").required("histogramNanosBase64").textValue())
                .getTotalCount());
        assertEquals(metrics.required("requestsSent"), metrics.required("responsesReceived"));
        for (String key : new String[] {"failed", "responseFailures", "echoMismatches", "droppedRequests"}) {
            assertEquals(0L, metrics.required(key).longValue());
        }
        Path evidence = Files.createDirectories(Path.of("target", "b1-pair-loopback")).resolve(result.getFileName());
        Files.copy(result, evidence);
        Report.JSON.writeValue(evidence.resolveSibling(evidence.getFileName() + ".build.json").toFile(), Map.of(
                "scope", "two JVMs on IPv4 loopback",
                "baseRevision", json.required("environment").required("approokCommit").asText(),
                "reportSha256", checksum(evidence),
                "benchmarksSha256", codeChecksum(Bench.class),
                "coreSha256", codeChecksum(com.approok.core.Context.class),
                "webSha256", codeChecksum(com.approok.web.http.discoveryV2.HttpDiscoveryV2.class)));
        System.out.println("B1 functional report " + evidence);
        System.out.printf("B1 loopback Java %s Production members=2/2 changes=0 TCP Discovery=mTLS Node TCP=mTLS "
                + "remoteWorkers=1 verified=%d/%d sample=%d failures=0 drops=0 mismatches=0%n",
                Runtime.version(), metrics.get("responsesReceived").longValue(), metrics.get("requestsSent").longValue(), successes);
    }

    private static String codeChecksum(Class<?> type) throws Exception {
        return checksum(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()));
    }

    // JARs and reports use a file digest. For a reactor output, include each class name and its bytes.
    private static String checksum(Path path) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        if (Files.isDirectory(path)) {
            try (var files = Files.walk(path)) {
                for (Path file : files.filter(f -> f.toString().endsWith(".class")).sorted().toList()) {
                    var relative = path.relativize(file).toString().replace('\\', '/');
                    digest.update(relative.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    digest.update((byte) 0);
                    digest.update(Files.readAllBytes(file));
                }
            }
        } else {
            digest.update(Files.readAllBytes(path));
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private Path inputs() throws Exception {
        String text = Files.readString(Path.of("b1-pair.example.properties"))
                .replace("warmup-s=10", "warmup-s=1").replace("duration-s=30", "duration-s=2");
        var ports = new ArrayList<ServerSocket>();
        try {
            for (String key : new String[] {"driver.discoveryPort", "driver.nodePort", "worker.discoveryPort", "worker.nodePort"}) {
                var socket = new ServerSocket(0, 1, InetAddress.getByName(B1Pair.HOST));
                ports.add(socket);
                text = text.replaceFirst(key + "=[0-9]+", key + "=" + socket.getLocalPort());
            }
            return Files.writeString(work.resolve("pair.properties"), text);
        } finally {
            for (var socket : ports) socket.close();
        }
    }

    private static java.security.cert.Certificate identity(Path dir, B1Pair.Member member) throws Exception {
        String password = UUID.randomUUID().toString();
        Path store = dir.resolve("identity.jks");
        var command = new ProcessBuilder(tool("keytool"), "-genkeypair", "-alias", "member",
                "-dname", "CN=loopback " + member.name(), "-keyalg", "RSA", "-keysize", "2048", "-validity", "1",
                "-ext", "SAN=IP:" + B1Pair.HOST + ",URI:" + member.identityUri(), "-ext", "EKU=serverAuth,clientAuth",
                "-keystore", store.toString(), "-storetype", "JKS", "-storepass:env", "B1_TEMP_PASS",
                "-keypass:env", "B1_TEMP_PASS");
        command.environment().put("B1_TEMP_PASS", password);
        var keytool = command.redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            assertTrue(keytool.waitFor(15, SECONDS));
            assertEquals(0, keytool.exitValue(), "Could not prepare a temporary member certificate");
        } finally {
            stop(keytool);
        }
        Files.writeString(dir.resolve("identity.password"), password);
        return KeyStore.getInstance(store.toFile(), password.toCharArray()).getCertificate("member");
    }

    private static void trust(Path dir, java.security.cert.Certificate peer) throws Exception {
        String password = UUID.randomUUID().toString();
        var store = KeyStore.getInstance("JKS");
        store.load(null, null);
        store.setCertificateEntry("peer", peer);
        try (var output = Files.newOutputStream(dir.resolve("trust.jks"))) {
            store.store(output, password.toCharArray());
        }
        Files.writeString(dir.resolve("trust.password"), password);
    }

    private static String tool(String name) {
        return Path.of(System.getProperty("java.home"), "bin", name).toString();
    }

    private Process start(String role, Path inputs, Path tls) throws Exception {
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ProcessBuilder(tool("java"), "-XX:ActiveProcessorCount=2", "-Xms32m", "-Xmx192m",
                "-cp", cp, Bench.class.getName(), "b1-pair", role, inputs.toString());
        command.environment().put("APPROOK_B1_TLS_DIR", tls.toString());
        String revision = System.getProperty("approok.bench.commit");
        if (revision != null) {
            assertTrue(revision.matches("[0-9a-f]{40}"), "Expected the full AppRook base revision");
            command.environment().put("APPROOK_BENCH_COMMIT", revision);
        }
        return command.directory(work.toFile()).redirectErrorStream(true)
                .redirectOutput(work.resolve(role + ".log").toFile()).start();
    }

    private static void stop(Process process) throws InterruptedException {
        if (process.isAlive()) process.destroyForcibly().waitFor(5, SECONDS);
    }

    private String log(String role) {
        try {
            return new String(Files.readAllBytes(work.resolve(role + ".log")), java.nio.charset.StandardCharsets.UTF_8);
        } catch (java.io.IOException unavailable) {
            return "";
        }
    }

    private String diagnostics() {
        return (log("worker") + "\n" + log("driver")).lines()
                .filter(s -> s.contains("B1 PAIR") || s.contains("Exception") || s.contains("Error")
                        || s.contains("com.approok.bench.") || s.contains("Caused by") || s.contains("Discovery")
                        || s.contains("started") || s.contains("Cluster") || s.contains("[ERROR]"))
                .limit(30).collect(java.util.stream.Collectors.joining("\n"));
    }
}
