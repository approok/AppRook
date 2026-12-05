package com.approok.examples.management;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.approok.core.Context;
import com.approok.examples.stream.TcpFileStreamReceiver;
import com.approok.examples.stream.TcpFileStreamSender;

/** Runs real loopback file transfers from the Management JVM to temporary receiver JVMs. */
final class DemoStreamTraffic implements AutoCloseable {
    private static final String READY = "Receiver listening on port ";
    private final Path folder;
    private final Path source;
    private final Thread driver;
    private volatile Process receiver;

    static DemoStreamTraffic start(Context sender, Path runDirectory) throws IOException {
        return new DemoStreamTraffic(sender, Files.createDirectory(runDirectory.resolve("stream-demo")));
    }

    private DemoStreamTraffic(Context sender, Path folder) throws IOException {
        this.folder = folder;
        byte[] data = new byte[12_305];
        for (int index = 0; index < data.length; index++) data[index] = (byte) index;
        source = Files.write(folder.resolve("source.bin"), data);
        driver = Thread.ofVirtual().name("demo-stream-traffic").start(() -> run(sender));
    }

    private void run(Context sender) {
        try {
            while (!Thread.currentThread().isInterrupted()) {
                transfer(sender, false);
                transfer(sender, true);
                Files.writeString(folder.resolve("verified.txt"),
                        "Completed output matched 12305 bytes. Interrupted output was discarded.");
                Thread.sleep(8_000);
            }
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
        } catch (Exception failure) {
            if (!Thread.currentThread().isInterrupted()) {
                System.err.println("Stream demo failed: " + failure.getMessage());
            }
        }
    }

    private void transfer(Context sender, boolean interrupt) throws Exception {
        var destination = folder.resolve(interrupt ? "interrupted.bin" : "completed.bin");
        Files.deleteIfExists(destination);
        String executable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        String java = Path.of(System.getProperty("java.home"), "bin", executable).toString();
        var command = new ArrayList<>(List.of(java, "-cp", System.getProperty("java.class.path"),
                TcpFileStreamReceiver.class.getName(), "0", destination.toString(), "--paced"));
        if (interrupt) command.add("--interrupt");

        Process child = new ProcessBuilder(command).redirectErrorStream(true).start();
        receiver = child;
        try (var output = new BufferedReader(new InputStreamReader(child.getInputStream(), StandardCharsets.UTF_8))) {
            // Poll the child to keep startup bounded and allow launcher shutdown during a stalled read.
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            int port = 0;
            while (child.isAlive() && System.nanoTime() < deadline) {
                if (!output.ready()) {
                    Thread.sleep(40);
                    continue;
                }
                String line = output.readLine();
                if (line != null && line.startsWith(READY)) {
                    port = Integer.parseInt(line.substring(READY.length()).trim());
                    break;
                }
            }
            if (port == 0) throw new IOException("Receiver did not start");
            int result = TcpFileStreamSender.send(sender, port, source);
            if ((interrupt ? result != 2 : result != 0) || !child.waitFor(10, TimeUnit.SECONDS) || child.exitValue() != 0) {
                throw new IOException("Unexpected receiver or sender result");
            }
            if (interrupt ? Files.exists(destination) : Files.mismatch(source, destination) != -1) {
                throw new IOException("Unexpected demo output");
            }
        } finally {
            if (child.isAlive()) child.destroyForcibly();
            receiver = null;
        }
    }

    @Override
    public void close() throws InterruptedException {
        driver.interrupt();
        var child = receiver;
        if (child != null) child.destroy();
        driver.join(5_000);
    }
}
