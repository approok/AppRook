package com.approok.examples.management;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/** Starts the reference Management cluster and generates synthetic REST, EventBus and TCP traffic. */
public final class ManagementDemoLauncher {

    private static final int DEFAULT_BASE_PORT = 19800;
    static final List<String> ROLES = List.of(
            "discovery", "eventbus", "auth", "orders", "inventory", "catalog", "payments", "shipping",
            "gateway", "management");
    private static final List<String> RESTARTABLE = List.of("catalog", "eventbus");
    private static final String READY = "APPROOK_DEMO_READY ";

    private ManagementDemoLauncher() {
    }

    /**
     * Starts all ten nodes and sends periodic HTTP, HTTPS, EventBus and TCP requests after verification.
     * Stop with Ctrl+C or create {@code stop} in the run directory.
     *
     * @param args optional {@code --smoke}, base port, new run directory and previous management administrator file, in that order
     * @throws Exception if startup or a smoke check fails
     */
    public static void main(String[] args) throws Exception {
        boolean smoke = args.length > 0 && "--smoke".equals(args[0]);
        int offset = smoke ? 1 : 0;
        int count = args.length - offset;
        if (count > 3) {
            throw new IllegalArgumentException(
                    "Usage: ManagementDemoLauncher [--smoke] [base-port] [run-directory] [administrator-file]");
        }
        int basePort = count >= 1 ? Integer.parseInt(args[offset]) : DEFAULT_BASE_PORT;
        boolean secondGateway = Boolean.parseBoolean(System.getenv("APPROOK_DEMO_SECOND_GATEWAY"));
        int lastOffset = DemoNode.LAST_PORT_OFFSET;
        if (basePort < 1024 || basePort > 65535 - lastOffset) {
            throw new IllegalArgumentException("The base port must be between 1024 and " + (65535 - lastOffset));
        }
        Path administrator = count == 3 ? Path.of(args[offset + 2]) : null;
        if (administrator != null && !Files.isRegularFile(administrator, LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("The previous management administrator file must be a regular file");
        }
        Path directory = count >= 2 ? Files.createDirectory(Path.of(args[offset + 1]).toAbsolutePath())
                : Files.createTempDirectory("approok-management-demo-");
        if (administrator != null) {
            DemoManagement.writePrivate(directory.resolve(DemoManagement.USER_FILE), Files.readString(administrator));
        }
        importWorkloadHistory(directory, System.getenv("APPROOK_DEMO_PRIOR_WORKLOAD_STORE"));
        System.out.println("Run directory: " + directory);
        String telemetry = DemoTelemetryProfile.resolve(directory, System.getenv(DemoTelemetryProfile.ENV));

        try (var nodes = new DemoProcesses(directory, basePort, telemetry)) {
            var hook = new Thread(nodes::close, "stop-management-demo");
            Runtime.getRuntime().addShutdownHook(hook);
            try {
                for (String role : ROLES) {
                    nodes.start(role);
                }
                if (secondGateway) nodes.start("gateway2");
                try (var probe = new DemoProbe(basePort, directory);
                        var traffic = new DemoTraffic(basePort, directory, probe)) {
                    probe.verify(administrator != null);
                    traffic.verify();
                    System.out.println("Synthetic traffic verified: gateway HTTP, Payments HTTPS, remote EventBus, Catalog and Shipping TCP.");
                    System.out.printf("Management UI: https://127.0.0.1:%d/mgt/ui/%n", basePort + 5);
                    if (!smoke && administrator == null) {
                        System.out.println("One-time Management setup code: " + directory.resolve(DemoManagement.SETUP_CODE_FILE));
                    }
                    System.out.println("Local HTTPS certificate: " + directory.resolve("management-cert.pem"));
                    System.out.println("Payments HTTPS certificate: " + directory.resolve(DemoNode.PAYMENTS_CERTIFICATE));
                    System.out.println("APPROOK_DEMO_CLUSTER_READY");
                    System.out.flush();
                    if (!smoke) {
                        traffic.start();
                        keepRunning(nodes, directory);
                    }
                }
            } finally {
                // The hook owns cleanup on Ctrl+C. The resource handles it on normal exit.
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException shuttingDown) {
                    // The JVM is already running its shutdown hooks.
                }
            }
        }
    }

    private static void importWorkloadHistory(Path directory, String previous) throws IOException {
        if (previous == null) return;
        Path source = Path.of(previous);
        if (!Files.isRegularFile(source.resolve("store.json"), LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Previous workload history is missing its manifest");
        }
        Path target = Files.createDirectories(directory.resolve("node-resource-history").resolve("workload-history"));
        try (var files = Files.list(source)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && (name.equals("store.json")
                        || name.equals("legacy-sources.json") || name.matches("[0-9]+\\.trend\\.json"))) {
                    Files.copy(file, target.resolve(name));
                }
            }
        }
    }

    private static void keepRunning(DemoProcesses nodes, Path directory) throws Exception {
        Path stop = directory.resolve("stop");
        while (!Files.exists(stop)) {
            for (String role : RESTARTABLE) {
                if (Files.deleteIfExists(directory.resolve("restart-" + role))) nodes.restart(role);
            }
            nodes.checkRunning();
            Thread.sleep(Duration.ofSeconds(2));
        }
    }

    /**
     * Tracks and shuts down the child processes started for the demo.
     */
    private static final class DemoProcesses implements AutoCloseable {
        private final Path directory;
        private final int basePort;
        private final String telemetry;
        private final List<Child> children = new CopyOnWriteArrayList<>();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final String classpath = Arrays.stream(System.getProperty("java.class.path").split(File.pathSeparator))
                .map(entry -> Path.of(entry).toAbsolutePath().toString())
                .collect(Collectors.joining(File.pathSeparator));

        private DemoProcesses(Path directory, int basePort, String telemetry) {
            this.directory = directory;
            this.basePort = basePort;
            this.telemetry = telemetry;
        }

        private void start(String role) throws Exception {
            String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            Path executable = Path.of(System.getProperty("java.home"), "bin", java);
            Path log = directory.resolve(role + ".log");
            var builder = new ProcessBuilder(executable.toString(), "-Dfile.encoding=UTF-8", "-cp", classpath,
                    DemoNode.class.getName(), role, Integer.toString(basePort), directory.toString())
                    .directory(directory.toFile()).redirectErrorStream(true);
            builder.environment().put(DemoTelemetryProfile.ENV, telemetry);
            Process process = builder.start();
            children.add(new Child(role, process, log));

            var ready = new CompletableFuture<Void>();
            Thread.startVirtualThread(() -> {
                try (var input = process.inputReader(); var output = Files.newBufferedWriter(log)) {
                    for (String line; (line = input.readLine()) != null;) {
                        output.write(line);
                        output.newLine();
                        output.flush();
                        if (line.equals(READY + role)) {
                            ready.complete(null);
                        }
                    }
                    ready.completeExceptionally(new IOException("Node exited before readiness"));
                } catch (IOException failure) {
                    ready.completeExceptionally(failure);
                }
            });
            try {
                ready.get(40, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new IOException("Could not start " + role + ". See " + log, failure);
            }
            System.out.println("Ready: " + role);
        }

        private void restart(String role) throws Exception {
            var previous = children.stream().filter(child -> child.role().equals(role)).findFirst().orElseThrow();
            Process process = previous.process();
            process.getOutputStream().close();
            if (!process.waitFor(15, TimeUnit.SECONDS)) {
                throw new IOException("Could not stop " + role + " for restart. See " + previous.log());
            }
            children.remove(previous);
            start(role);
        }

        private void checkRunning() throws IOException {
            for (Child child : children) {
                if (!child.process().isAlive()) {
                    throw new IOException(child.role() + " exited. See " + child.log());
                }
            }
        }

        @Override
        public void close() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            for (Child child : children.reversed()) {
                try {
                    child.process().getOutputStream().close();
                } catch (IOException failure) {
                    System.err.println("Could not signal " + child.role() + " to stop: " + failure.getMessage());
                }
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            for (Child child : children.reversed()) {
                Process process = child.process();
                try {
                    if (!process.waitFor(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS)) {
                        process.destroyForcibly().waitFor(2, TimeUnit.SECONDS);
                    }
                } catch (InterruptedException interrupted) {
                    process.destroyForcibly();
                    Thread.currentThread().interrupt();
                }
            }
            cleanCredentials();
        }

        private void cleanCredentials() {
            delete(DemoManagement.SETUP_CODE_FILE);
            delete("auth-demo-password");
            for (String keys : List.of("management-tls", "payments-tls", "auth-signing")) {
                delete(keys + "/server.p12");
                delete(keys + "/trust.p12");
                delete(keys + "/keytool.log");
                delete(keys);
            }
        }

        private void delete(String relative) {
            try {
                Files.deleteIfExists(directory.resolve(relative));
            } catch (IOException failure) {
                System.err.println("Could not clean up " + relative + ": " + failure.getMessage());
            }
        }
    }

    /**
     * Associates a launched demo process with its identity.
     */
    private record Child(String role, Process process, Path log) {
    }
}
