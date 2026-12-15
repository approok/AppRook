package com.approok.examples.helloworld;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

class HelloWorldIsolationTest {
    private static final String GREETING = "Hello from AppRook! Application: hello-world";
    private static final String OS = System.getProperty("os.name").toLowerCase(Locale.ROOT);

    @TempDir
    Path directory;

    @Test
    void embeddedHelloWorldGreetsWithoutOpeningNetworkListenersAndExitsNormally() throws Exception {
        Path runDirectory = Files.createDirectory(directory.resolve("run"));
        Path log = directory.resolve("hello-world.log");
        String java = OS.startsWith("windows") ? "java.exe" : "java";
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                "-XX:ActiveProcessorCount=2", "-cp", classpath, HeldHelloWorld.class.getName());
        builder.environment().keySet().removeIf(key -> key.toUpperCase(Locale.ROOT).startsWith("APPROOK_")
                || Set.of("JDK_JAVA_OPTIONS", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS").contains(key));
        var process = builder.directory(runDirectory.toFile()).redirectErrorStream(true)
                .redirectOutput(log.toFile()).start();
        try {
            awaitGreeting(process, log);
            assertTrue(process.isAlive(), "inspect the local application before it shuts down");

            if (OS.startsWith("windows") || OS.startsWith("linux")) {
                assertEquals(0, boundSocketCount(process.pid()), "the embedded example must not bind network listeners");
            }

            process.getOutputStream().write('q');
            process.getOutputStream().flush();
            assertTrue(process.waitFor(12, SECONDS), "HelloWorld did not finish its normal shutdown");
            assertEquals(0, process.exitValue(), read(log));
            assertEquals(1, read(log).lines().filter(GREETING::equals).count());
        } finally {
            if (process.isAlive()) process.destroyForcibly().waitFor(5, SECONDS);
        }
    }

    private static void awaitGreeting(Process process, Path log) throws Exception {
        long deadline = System.nanoTime() + SECONDS.toNanos(20);
        do {
            if (read(log).lines().anyMatch(GREETING::equals)) return;
            if (!process.isAlive()) fail("Embedded HelloWorld exited before its greeting:\n" + read(log));
            MILLISECONDS.sleep(25);
        } while (System.nanoTime() < deadline);
        fail("Embedded HelloWorld did not produce its greeting:\n" + read(log));
    }

    private long boundSocketCount(long pid) throws Exception {
        if (OS.startsWith("windows")) {
            Path capture = directory.resolve("netstat.log");
            var netstat = new ProcessBuilder("netstat.exe", "-a", "-n", "-o")
                    .redirectErrorStream(true).redirectOutput(capture.toFile()).start();
            try {
                assertTrue(netstat.waitFor(10, SECONDS), "could not inspect the embedded application's sockets");
                assertEquals(0, netstat.exitValue(), "netstat failed");
            } finally {
                if (netstat.isAlive()) netstat.destroyForcibly();
            }
            return read(capture).lines().map(line -> line.strip().split("\\s+"))
                    .filter(fields -> fields.length >= 4 && fields[fields.length - 1].equals(Long.toString(pid)))
                    .filter(fields -> fields[0].equals("UDP") || (fields[0].equals("TCP") && fields[2].endsWith(":0")))
                    .count();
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

        long count = 0;
        for (String table : new String[]{"tcp", "tcp6", "udp", "udp6"}) {
            Path tableFile = process.resolve("net").resolve(table);
            if (!Files.exists(tableFile)) continue;
            boolean tcp = table.startsWith("tcp");
            try (var rows = Files.lines(tableFile)) {
                count += rows.map(line -> line.strip().split("\\s+"))
                        .filter(fields -> fields.length > 9 && sockets.contains(fields[9]))
                        .filter(fields -> !tcp || fields[3].equals("0A"))
                        .count();
            }
        }
        return count;
    }

    private static String read(Path log) throws IOException {
        return new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
    }

    public static final class HeldHelloWorld {
        public static void main(String[] args) throws Exception {
            PrintStream output = System.out;
            var gatedOutput = new OutputStream() {
                private final ByteArrayOutputStream line = new ByteArrayOutputStream();

                @Override
                public void write(int value) throws IOException {
                    output.write(value);
                    if (value != '\n') {
                        line.write(value);
                        return;
                    }
                    output.flush();
                    String written = line.toString(StandardCharsets.UTF_8).replaceFirst("\\r$", "");
                    line.reset();
                    if (written.equals(GREETING) && System.in.read() != 'q') {
                        throw new IOException("Expected the test to release HelloWorld after inspection");
                    }
                }
            };
            try (var replacement = new PrintStream(gatedOutput, true, StandardCharsets.UTF_8)) {
                System.setOut(replacement);
                HelloWorld.main(new String[0]);
            } finally {
                System.setOut(output);
            }
        }
    }
}
