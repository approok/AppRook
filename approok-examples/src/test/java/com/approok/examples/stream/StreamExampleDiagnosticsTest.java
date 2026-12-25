package com.approok.examples.stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.json.JsonDecodeException;

class StreamExampleDiagnosticsTest {
    private static final String NAME = "example-input-Q7829";
    private static final String VALUE = "badValueQ7829";

    @TempDir Path directory;

    @Test
    void missingSourceReportsReasonWithoutSourcePath() throws Exception {
        Path settings = Files.writeString(directory.resolve("settings.json"),
                "{\"sourceFile\":\"" + NAME + ".bin\"}");
        String output = failure(FileStreamExample.class, IOException.class, "-c", "--f", settings.toString());
        assertTrue(output.contains("regular file"));
    }

    @Test
    void missingSettingsKeepsFileErrorTypeWithoutPath() throws Exception {
        String output = failure(FileStreamExample.class, NoSuchFileException.class,
                "-c", "--f", directory.resolve(NAME + ".json").toString());
        assertTrue(output.contains("configuration"));
    }

    @Test
    void directoryAsSettingsPreservesReadErrorWithoutPath() throws Exception {
        Path settings = Files.createDirectory(directory.resolve(NAME));
        // File systems differ in the error they report when reading a directory.
        IOException nativeError = assertThrows(IOException.class, () -> Files.readString(settings));
        String output = failure(FileStreamExample.class, nativeError.getClass(), "-c", "--f", settings.toString());
        if (nativeError instanceof AccessDeniedException) {
            assertTrue(output.contains("Access denied") && output.contains("configuration"));
        }
    }

    @Test
    void malformedSettingsDoNotEchoInput() throws Exception {
        Path settings = Files.writeString(directory.resolve(NAME + ".json"), "{\"sourceFile\":" + VALUE + "}");
        String output = failure(FileStreamExample.class, JsonDecodeException.class, "-c", "--f", settings.toString());
        assertTrue(output.contains("JSON"));
    }

    @Test
    void existingDestinationIsPreservedWithoutDisclosingItsPath() throws Exception {
        Path destination = Files.writeString(directory.resolve(NAME + ".bin"), VALUE);
        String output = failure(TcpFileStreamReceiver.class, IOException.class, "0", destination.toString());
        assertTrue(output.contains("already exists"));
        assertTrue(VALUE.equals(Files.readString(destination)), "Existing file was modified");
    }

    @Test
    void missingDestinationDirectoryKeepsFileErrorTypeWithoutStagingName() throws Exception {
        Path destination = directory.resolve(NAME).resolve("output.bin");
        String output = failure(TcpFileStreamReceiver.class, NoSuchFileException.class, "0", destination.toString());
        assertTrue(output.contains("directory"));
        assertFalse(Files.exists(destination));
    }

    @Test
    void senderRejectsNonNumericPortWithoutEchoingIt() throws Exception {
        assertTrue(failure(TcpFileStreamSender.class, NumberFormatException.class, VALUE, NAME).contains("port"));
    }

    @Test
    void receiverRejectsNonNumericPortWithoutEchoingIt() throws Exception {
        assertTrue(failure(TcpFileStreamReceiver.class, NumberFormatException.class, VALUE, NAME).contains("port"));
    }

    @Test
    void receiverKeepsStartupAndShutdownDiagnosticsWithoutEndpoint() throws Exception {
        String output = run(TcpFileStreamExample.class, 0, List.of());
        assertTrue(output.contains("complete transfer verified byte for byte (12305 bytes)"));
        assertTrue(output.contains("empty transfer verified byte for byte (0 bytes)"));
        assertTrue(output.contains("Interrupted TCP transfer verified; no destination or staging file remains"));
        Path work;
        try (var paths = Files.list(directory)) {
            work = paths.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("approok-tcp-file-stream-"))
                    .findFirst().orElseThrow();
        }
        for (String name : List.of("complete", "empty", "interrupted")) {
            String log = Files.readString(work.resolve(name + "-receiver.log"));
            assertTrue(log.contains("Stream Server Started"));
            assertTrue(log.contains("Server channel closed"));
            assertTrue(log.contains("SSL/TLS=false"));
            assertTrue(log.lines().anyMatch(s -> s.matches("Receiver listening on port [1-9][0-9]{0,4}")));
            assertPrivate(log);
            assertPrivate(Files.readString(work.resolve(name + "-sender.log")));
        }
    }

    @Test
    void unavailableReferenceReceiverDoesNotExposeChildLogPath() throws Exception {
        Path empty = Files.createDirectory(directory.resolve(NAME));
        String output = run(TcpFileStreamExample.class, 1, List.of("-Dapprook.stream.legacyClasspath=" + empty));
        assertTrue(output.contains(IOException.class.getName()));
        assertTrue(output.contains("listening port"));
    }

    private String failure(Class<?> entryPoint, Class<? extends Exception> type, String... args) throws Exception {
        String output = run(entryPoint, 1, List.of(), args);
        assertTrue(output.contains("Exception in thread \"main\" " + type.getName() + ":"), "Unexpected error type");
        return output;
    }

    private void assertPrivate(String output) {
        assertFalse(output.contains(directory.toString()), "Temporary path appeared in output");
        assertFalse(output.contains(NAME) || output.contains(".part") || output.contains(".bin")
                || output.contains(".log"), "File name appeared in output");
        assertFalse(output.contains(VALUE), "Rejected input appeared in output");
        assertFalse(output.contains("127.0.0.1") || output.contains("address=["), "Endpoint appeared in output");
    }

    private String run(Class<?> entryPoint, int expected, List<String> options, String... args) throws Exception {
        Path java = Path.of(System.getProperty("java.home"), "bin",
                System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java");
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        var command = new ArrayList<>(List.of(java.toString(), "-Djava.io.tmpdir=" + directory,
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8"));
        command.addAll(options);
        command.addAll(List.of("-cp", cp, entryPoint.getName()));
        command.addAll(List.of(args));
        Path console = directory.resolve("console.txt");
        Process child = new ProcessBuilder(command).directory(directory.toFile())
                .redirectErrorStream(true).redirectOutput(console.toFile()).start();
        try {
            assertTrue(child.waitFor(120, TimeUnit.SECONDS), "Example did not finish");
            assertEquals(expected, child.exitValue());
            String output = Files.readString(console);
            assertPrivate(output);
            return output;
        } finally {
            if (child.isAlive()) {
                child.descendants().forEach(ProcessHandle::destroyForcibly);
                child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
            }
        }
    }
}
