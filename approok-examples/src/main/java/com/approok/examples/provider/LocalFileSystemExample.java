package com.approok.examples.provider;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;

import com.approok.examples.support.ExampleSupport;
import com.approok.provider.filesystem.LocalFileSystemProvider;

/** Writes and reads a local file through AppRook's filesystem provider. */
public final class LocalFileSystemExample {
    private static final String CONFIG = "/examples/provider/local-filesystem.json";

    private LocalFileSystemExample() {
    }

    /**
     * Writes the configured text as UTF-8, reads it back through the same provider,
     * and checks every byte. Prints the path to the retained file.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws IOException if the settings or file cannot be read, the write fails, or the contents differ
     */
    public static void main(String[] args) throws IOException {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        if (!(settings.getValue("content") instanceof String content)) {
            throw new IllegalArgumentException("Set content to a string");
        }

        byte[] expected = content.getBytes(StandardCharsets.UTF_8);
        var directory = Files.createTempDirectory("approok-local-filesystem-");
        var file = directory.resolve("message.txt");
        var provider = new LocalFileSystemProvider();
        provider.writeFile(file, expected);
        byte[] actual = provider.readFile(file);
        if (!Arrays.equals(expected, actual)) {
            throw new IOException("File contents differ from the bytes written to " + file);
        }

        System.out.println("File = " + file);
        System.out.printf("Wrote and read %d bytes through LocalFileSystemProvider%n", actual.length);
        System.out.println("Local filesystem round trip verified byte for byte");
    }
}
