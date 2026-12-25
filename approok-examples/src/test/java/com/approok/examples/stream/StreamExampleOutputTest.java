package com.approok.examples.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StreamExampleOutputTest {
    @TempDir Path directory;

    @Test
    void localSummaryReportsSizeWithoutPathsNamesOrContents() throws Exception {
        String content = "synthetic-stream-marker";
        String name = "sample-input-190.bin";
        Path source = Files.writeString(directory.resolve(name), content);
        Files.writeString(directory.resolve("settings.json"),
                "{\"sourceFile\":\"" + name + "\",\"chunkBytes\":8}");

        String output = run(FileStreamExample.class, "-c", "--f", "settings.json");
        assertTrue(output.contains("Transferred " + Files.size(source) + " bytes in 3 chunks"));
        assertTrue(output.contains("Stream transfer verified byte for byte"));
        assertFalse(output.contains(content), "Local output includes file contents");
        assertFalse(output.contains(name), "Local output includes the source name");
        assertFalse(output.contains("destination.bin"), "Local output includes the destination name");
        assertFalse(output.contains(directory.toString()), "Local output includes a path");
    }

    @Test
    void tcpSummaryReportsResultsWithoutTheWorkingDirectory() throws Exception {
        String output = run(TcpFileStreamExample.class);
        assertTrue(output.contains("complete transfer verified byte for byte (12305 bytes)"));
        assertTrue(output.contains("empty transfer verified byte for byte (0 bytes)"));
        assertTrue(output.contains("Interrupted TCP transfer verified; no destination or staging file remains"));
        assertFalse(output.contains("approok-tcp-file-stream-"), "TCP output includes the run directory");
        assertFalse(output.contains(directory.toString()), "TCP output includes a path");
        assertFalse(output.contains(".bin"), "TCP output includes a file name");
    }

    private String run(Class<?> example, String... args) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ArrayList<>(List.of(java.toString(), "-Djava.io.tmpdir=" + directory,
                "-Duser.language=en", "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8",
                "-cp", classpath, example.getName()));
        command.addAll(List.of(args));
        Path output = directory.resolve("console.log");
        Process process = new ProcessBuilder(command).directory(directory.toFile())
                .redirectErrorStream(true).redirectOutput(output.toFile()).start();
        try {
            assertTrue(process.waitFor(120, TimeUnit.SECONDS), "Stream example timed out");
            assertEquals(0, process.exitValue(), "Stream example failed");
            return Files.readString(output);
        } finally {
            if (process.isAlive()) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }
}
