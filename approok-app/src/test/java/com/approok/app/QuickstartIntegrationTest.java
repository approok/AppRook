package com.approok.app;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.regex.Pattern;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class QuickstartIntegrationTest {
    private static final String CLASS_NAME = "com.approok.app.Quickstart";
    private static final String MISSING_MAIN = "QUICKSTART_ENTRYPOINT_MISSING";
    private static final String SHUTDOWN_HOOK = "TEST_JVM_SHUTDOWN_HELD";
    private static final Pattern READY_URL = Pattern.compile("http://127\\.0\\.0\\.1:[1-9][0-9]{0,4}/(?![A-Za-z0-9_/#?])");
    private static final String OS = System.getProperty("os.name").toLowerCase(Locale.ROOT);

    @TempDir
    Path directory;

    @Test
    void startsIndependentLoopbackEndpointsAndReleasesTheirPortsOnNormalShutdown() throws Exception {
        try (var first = start("first")) {
            URI firstUri = first.awaitReady();
            checkEndpoint(first, firstUri);

            try (var second = start("second")) {
                URI secondUri = second.awaitReady();
                assertNotEquals(firstUri.getPort(), secondUri.getPort(),
                        "concurrent no-config launches must receive different available ports");
                checkEndpoint(second, secondUri);
                second.stopNormally(secondUri.getPort());
            }

            first.stopNormally(firstUri.getPort());
        }
    }

    private Launch start(String name) throws IOException {
        Path runDirectory = Files.createDirectory(directory.resolve(name));
        Path log = directory.resolve(name + ".log");
        String java = OS.startsWith("windows") ? "java.exe" : "java";
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-XX:ActiveProcessorCount=2", "-cp", classpath, Child.class.getName());
        builder.environment().keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("APPROOK_")
                || Set.of("JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS").contains(key));
        return new Launch(builder.directory(runDirectory.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start(), log);
    }

    private void checkEndpoint(Launch launch, URI uri) throws Exception {
        assertTrue(uri.getPort() > 0 && uri.getPort() <= 65_535, "invalid HTTP port in the ready URL");
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(4)).GET().build();
        try (var client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY)
                .connectTimeout(Duration.ofSeconds(3)).version(HttpClient.Version.HTTP_1_1).build()) {
            var response = client.send(request, HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, response.statusCode());
            assertArrayEquals("AppRook is running\n".getBytes(StandardCharsets.UTF_8), response.body());
        }

        var javaExecutables = Set.of("java", "java.exe", "javaw", "javaw.exe");
        var childJvms = launch.rememberDescendants().stream().flatMap(child -> child.info().command().stream())
                .map(command -> Path.of(command).getFileName().toString().toLowerCase(Locale.ROOT))
                .filter(javaExecutables::contains).toList();
        assertTrue(childJvms.isEmpty(), "Quickstart must run in one JVM");
        if (OS.startsWith("windows") || OS.startsWith("linux")) {
            assertEquals(Set.of("TCP 127.0.0.1:" + uri.getPort()), boundEndpoints(launch.process.pid()),
                    "Quickstart must only bind its advertised loopback HTTP listener");
        }
    }

    private Set<String> boundEndpoints(long pid) throws Exception {
        if (OS.startsWith("windows")) {
            Path output = Files.createTempFile(directory, "netstat-", ".log");
            var netstat = new ProcessBuilder("netstat.exe", "-a", "-n", "-o")
                    .redirectErrorStream(true).redirectOutput(output.toFile()).start();
            try {
                assertTrue(netstat.waitFor(10, SECONDS), "could not inspect Quickstart sockets");
                assertEquals(0, netstat.exitValue(), "netstat failed");
            } finally {
                if (netstat.isAlive()) netstat.destroyForcibly();
            }
            var endpoints = new HashSet<String>();
            for (String line : read(output).lines().toList()) {
                String[] fields = line.strip().split("\\s+");
                if (fields.length < 4 || !fields[fields.length - 1].equals(Long.toString(pid))) continue;
                if (fields[0].equals("UDP") || (fields[0].equals("TCP") && fields[2].endsWith(":0"))) {
                    endpoints.add(fields[0] + " " + fields[1]);
                }
            }
            return endpoints;
        }

        Path process = Path.of("/proc", Long.toString(pid));
        var sockets = new HashSet<String>();
        try (var handles = Files.list(process.resolve("fd"))) {
            for (Path handle : handles.toList()) {
                try {
                    String target = Files.readSymbolicLink(handle).toString();
                    if (target.startsWith("socket:[") && target.endsWith("]")) {
                        sockets.add(target.substring("socket:[".length(), target.length() - 1));
                    }
                } catch (NoSuchFileException closed) {
                    // An unrelated descriptor can close while /proc is read.
                }
            }
        }
        var endpoints = new HashSet<String>();
        for (String table : new String[]{"tcp", "tcp6", "udp", "udp6"}) {
            Path tableFile = process.resolve("net").resolve(table);
            if (!Files.exists(tableFile)) continue;
            boolean tcp = table.startsWith("tcp");
            for (String line : Files.readAllLines(tableFile)) {
                String[] fields = line.strip().split("\\s+");
                if (fields.length > 9 && sockets.contains(fields[9]) && (!tcp || fields[3].equals("0A"))) {
                    endpoints.add((tcp ? "TCP " : "UDP ") + linuxEndpoint(fields[1]));
                }
            }
        }
        return endpoints;
    }

    private static String linuxEndpoint(String address) throws IOException {
        String[] fields = address.split(":");
        byte[] bytes = HexFormat.of().parseHex(fields[0]);
        if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN) {
            for (int i = 0; i < bytes.length; i += 4) {
                byte first = bytes[i];
                byte second = bytes[i + 1];
                bytes[i] = bytes[i + 3];
                bytes[i + 1] = bytes[i + 2];
                bytes[i + 2] = second;
                bytes[i + 3] = first;
            }
        }
        return InetAddress.getByAddress(bytes).getHostAddress() + ":" + Integer.parseInt(fields[1], 16);
    }

    private static String read(Path log) throws IOException {
        return new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
    }

    private static final class Launch implements AutoCloseable {
        private final Process process;
        private final Path log;
        private final Set<ProcessHandle> descendants = new LinkedHashSet<>();

        Launch(Process process, Path log) {
            this.process = process;
            this.log = log;
        }

        List<ProcessHandle> rememberDescendants() {
            if (!process.isAlive()) return List.of();
            var current = process.descendants().toList();
            descendants.addAll(current);
            return current;
        }

        URI awaitReady() throws Exception {
            long deadline = System.nanoTime() + SECONDS.toNanos(20);
            do {
                rememberDescendants();
                boolean running = process.isAlive();
                String output = output();
                if (output.contains(MISSING_MAIN)) fail("Expected public static void " + CLASS_NAME + ".main(String[])");
                var match = READY_URL.matcher(output);
                if (match.find()) return URI.create(match.group());
                if (!running) fail("Quickstart exited before publishing the ready URL:\n" + output);
                MILLISECONDS.sleep(25);
            } while (System.nanoTime() < deadline);
            return fail("No ready loopback URL from Quickstart:\n" + output());
        }

        void stopNormally(int port) throws Exception {
            rememberDescendants();
            send('q');
            awaitShutdownBarrier();
            awaitReleasedPortWhileChildIsAlive(port);
            send('r');

            assertTrue(process.waitFor(12, SECONDS), "Quickstart did not finish normal JVM shutdown");
            assertEquals(0, process.exitValue(), output());
        }

        private void send(int command) throws IOException {
            process.getOutputStream().write(command);
            process.getOutputStream().flush();
        }

        private void awaitShutdownBarrier() throws Exception {
            long deadline = System.nanoTime() + SECONDS.toNanos(8);
            do {
                rememberDescendants();
                assertTrue(process.isAlive(), "Quickstart exited before reaching the shutdown barrier");
                if (output().contains(SHUTDOWN_HOOK)) return;
                MILLISECONDS.sleep(25);
            } while (System.nanoTime() < deadline);
            fail("The child did not run JVM shutdown hooks:\n" + output());
        }

        private void awaitReleasedPortWhileChildIsAlive(int port) throws Exception {
            var endpoint = new InetSocketAddress(InetAddress.getByAddress(new byte[]{127, 0, 0, 1}), port);
            long deadline = System.nanoTime() + SECONDS.toNanos(12);
            IOException bindFailure = null;
            do {
                rememberDescendants();
                assertTrue(process.isAlive(), "the JVM exited before Quickstart released its HTTP listener");
                if (connectionRefused(endpoint)) {
                    try (var socket = new ServerSocket()) {
                        socket.setReuseAddress(true);
                        socket.bind(endpoint);
                        assertTrue(process.isAlive(), "the JVM must still be inside its shutdown hook after rebinding");
                        return;
                    } catch (IOException failure) {
                        bindFailure = failure;
                    }
                }
                MILLISECONDS.sleep(25);
            } while (System.nanoTime() < deadline);
            fail("Quickstart did not release its HTTP port while its JVM was still alive:\n" + output(), bindFailure);
        }

        private static boolean connectionRefused(InetSocketAddress endpoint) throws IOException {
            try (var socket = new Socket()) {
                socket.connect(endpoint, 250);
                return false;
            } catch (ConnectException refused) {
                return true;
            } catch (SocketTimeoutException pending) {
                return false;
            }
        }

        private String output() throws IOException {
            return read(log);
        }

        @Override
        public void close() {
            var root = process.toHandle();
            boolean interrupted = Thread.interrupted();
            try {
                rememberDescendants();
                descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                interrupted |= awaitTermination(descendants, 2);

                rememberDescendants();
                if (root.isAlive()) root.destroyForcibly();
                descendants.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
                var owned = new LinkedHashSet<>(descendants);
                owned.add(root);
                interrupted |= awaitTermination(owned, 5);
                var remaining = owned.stream().filter(ProcessHandle::isAlive).map(ProcessHandle::pid).toList();
                assertTrue(remaining.isEmpty(), () -> "Test processes remained alive after cleanup: " + remaining);
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }

        private static boolean awaitTermination(Set<ProcessHandle> processes, int seconds) {
            long deadline = System.nanoTime() + SECONDS.toNanos(seconds);
            boolean interrupted = false;
            while (processes.stream().anyMatch(ProcessHandle::isAlive) && System.nanoTime() < deadline) {
                try {
                    MILLISECONDS.sleep(25);
                } catch (InterruptedException cancellation) {
                    interrupted = true;
                }
            }
            return interrupted;
        }
    }

    public static final class Child {
        public static void main(String[] args) throws Exception {
            Method entry;
            try {
                entry = Class.forName(CLASS_NAME, false, Child.class.getClassLoader()).getMethod("main", String[].class);
            } catch (ClassNotFoundException | NoSuchMethodException missing) {
                System.out.println(MISSING_MAIN);
                return;
            }
            if (!Modifier.isStatic(entry.getModifiers()) || entry.getReturnType() != void.class) {
                System.out.println(MISSING_MAIN);
                return;
            }

            var release = new CountDownLatch(1);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                System.out.println(SHUTDOWN_HOOK);
                try {
                    release.await(24, SECONDS);
                } catch (InterruptedException cancellation) {
                    Thread.currentThread().interrupt();
                }
            }));
            Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    if (System.in.read() == 'q') {
                        Thread.ofPlatform().start(() -> System.exit(0));
                        System.in.read();
                    }
                } catch (IOException failure) {
                    throw new UncheckedIOException(failure);
                } finally {
                    release.countDown();
                }
            });
            entry.invoke(null, (Object) new String[0]);
        }
    }
}
