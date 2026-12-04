package com.approok.examples.stream;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import com.approok.core.message.Message;

/** Verifies complete, empty and interrupted TCP file streams with separate sender and receiver JVMs. */
public final class TcpFileStreamExample {

    private TcpFileStreamExample() {
    }

    /**
     * Checks final acknowledgement and byte equality for complete and empty files,
     * then verifies partial file cleanup after a deliberate disconnect.
     *
     * @param args unused command-line arguments
     * @throws Exception if a process, transfer or verification fails
     */
    public static void main(String[] args) throws Exception {
        Path directory = Files.createTempDirectory("approok-tcp-file-stream-");
        byte[] sample = new byte[3 * TcpFileStreamSender.CHUNK_BYTES + 17];
        for (int i = 0; i < sample.length; i++) {
            sample[i] = (byte) i;
        }
        byte[] delimiter = Message.TCP_MESSAGE_INDICATOR.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(delimiter, 0, sample, TcpFileStreamSender.CHUNK_BYTES + 23, delimiter.length);
        Path source = Files.write(directory.resolve("source.bin"), sample);
        System.out.println("TCP stream run directory: " + directory);

        String current = System.getProperty("java.class.path");
        transfer(directory, "complete", source, current, current);
        Path empty = Files.createFile(directory.resolve("empty.bin"));
        transfer(directory, "empty", empty, current, current);

        String legacy = System.getProperty("approok.stream.legacyClasspath");
        if (legacy != null && !legacy.isBlank()) {
            transfer(directory, "legacy-receiver", empty, current, legacy);
            transfer(directory, "legacy-sender", source, legacy, current);
        }

        Path interrupted = directory.resolve("interrupted.bin");
        run(directory, "interrupted", source, interrupted, true, current, current);
        try (var files = Files.list(directory)) {
            if (Files.exists(interrupted) || files.anyMatch(file -> file.toString().endsWith(".part"))) {
                throw new IOException("The interrupted stream left a final or staged file");
            }
        }
        System.out.println("Interrupted TCP transfer verified; no destination or staging file remains");
    }

    private static void transfer(Path directory, String label, Path source, String senderCp, String receiverCp)
            throws Exception {
        Path destination = directory.resolve(label.equals("complete") ? "received.bin" : label + "-received.bin");
        run(directory, label, source, destination, false, senderCp, receiverCp);
        if (Files.mismatch(source, destination) != -1) {
            throw new IOException("The received file differs from the source");
        }
        System.out.println(label + " transfer verified byte for byte (" + Files.size(source) + " bytes)");
    }

    private static void run(Path directory, String label, Path source, Path destination, boolean interrupt,
            String senderCp, String receiverCp) throws Exception {
        var receiverArgs = new ArrayList<>(List.of("0", destination.toString()));
        if (interrupt) {
            receiverArgs.add("--interrupt");
        }
        try (var receiver = Child.start(TcpFileStreamReceiver.class, receiverCp, directory.resolve(label + "-receiver.log"),
                receiverArgs)) {
            int port = receiver.awaitPort();
            try (var sender = Child.start(TcpFileStreamSender.class, senderCp, directory.resolve(label + "-sender.log"),
                    List.of(Integer.toString(port), source.toString()))) {
                if (interrupt) {
                    String senderLog = sender.awaitExit(TcpFileStreamSender.INTERRUPTED);
                    requireLine(senderLog, TcpFileStreamSender.DISCONNECTED + "1 link ACKs", sender.log());
                    if (senderLog.contains(TcpFileStreamSender.FINAL_ACK)) {
                        throw new IOException("Sender reported a final ACK for the interrupted transfer");
                    }
                    requireLine(receiver.awaitExit(0), TcpFileStreamReceiver.INTERRUPTED
                            + 2L * TcpFileStreamSender.CHUNK_BYTES + " bytes; staging file removed", receiver.log());
                } else {
                    long bytes = Files.size(source);
                    requireLine(sender.awaitExit(0), TcpFileStreamSender.FINAL_ACK + bytes + " bytes", sender.log());
                    requireLine(receiver.awaitExit(0), TcpFileStreamReceiver.DELIVERED
                            + bytes + " bytes; final ACK sent", receiver.log());
                }
            }
        }
    }

    private static void requireLine(String output, String line, Path log) throws IOException {
        if (output.lines().noneMatch(line::equals)) {
            throw new IOException("Expected '" + line + "'. See " + log);
        }
        System.out.println(line);
    }

    private record Child(Process process, Path log) implements AutoCloseable {
        private static Child start(Class<?> entryPoint, String classpath, Path log, List<String> args) throws IOException {
            Path bin = Path.of(System.getProperty("java.home"), "bin");
            Path java = bin.resolve(System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
            var command = new ArrayList<>(List.of(java.toString(), "-Dstdout.encoding=UTF-8",
                    "-Dstderr.encoding=UTF-8", "-cp", classpath, entryPoint.getName()));
            command.addAll(args);
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
            return new Child(process, log);
        }

        private int awaitPort() throws Exception {
            long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
            while (process.isAlive() && System.nanoTime() < deadline) {
                // A log snapshot can end in the middle of a character or a line.
                String output = new String(Files.readAllBytes(log), StandardCharsets.UTF_8);
                for (String line : output.lines().toList()) {
                    if (line.startsWith(TcpFileStreamReceiver.READY) && output.contains(line + System.lineSeparator())) {
                        return Integer.parseInt(line.substring(TcpFileStreamReceiver.READY.length()));
                    }
                }
                Thread.sleep(50);
            }
            throw new IOException("Receiver did not report a listening port. See " + log);
        }

        private String awaitExit(int expected) throws IOException, InterruptedException {
            if (!process.waitFor(25, TimeUnit.SECONDS)) {
                throw new IOException("Child did not exit within 25 seconds. See " + log);
            }
            if (process.exitValue() != expected) {
                throw new IOException("Child exit status " + process.exitValue() + ", expected " + expected + ". See " + log);
            }
            return Files.readString(log);
        }

        @Override
        public void close() throws InterruptedException {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }
}
