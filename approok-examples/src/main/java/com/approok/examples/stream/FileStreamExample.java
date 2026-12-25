package com.approok.examples.stream;

import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import com.approok.core.async.Futures;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.examples.support.ExampleSupport;
import com.approok.stream.chain.ChainLink;
import com.approok.stream.provider.FileInputSource;
import com.approok.stream.provider.FileOutputTarget;

/** Streams a local file through AppRook file providers and verifies the resulting bytes. */
public final class FileStreamExample {
    private static final String CONFIG = "/examples/stream/file-stream.json";
    private static final String CHAIN_ID = "file-stream-example";
    private static final int DEFAULT_CHUNK_BYTES = 8_192;

    private FileStreamExample() {
    }

    /**
     * Streams a binary sample or a configured source file to a new destination. Checks
     * byte-for-byte equality after closing both file providers and reports the transfer size.
     *
     * @param args empty to use the bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if configuration, transfer, or byte verification fails
     */
    public static void main(String[] args) throws Exception {
        JsonObject settings;
        try {
            settings = ExampleSupport.readConfig(CONFIG, args);
        } catch (NoSuchFileException missing) {
            throw new NoSuchFileException(null, null, "Stream configuration file not found");
        } catch (AccessDeniedException denied) {
            throw new AccessDeniedException(null, null,
                    "Access denied reading stream configuration. Supply a readable file");
        } catch (JsonDecodeException malformed) {
            // The parser's diagnostic may quote the input in an uncaught exception.
            throw new JsonDecodeException("Invalid JSON in the stream configuration");
        }
        int chunkBytes = settings.getInteger("chunkBytes", DEFAULT_CHUNK_BYTES);
        if (chunkBytes <= 0) {
            throw new IllegalArgumentException("Set chunkBytes to a positive integer");
        }

        String configuredSource = settings.getString("sourceFile");
        Path source = configuredSource == null ? null : Path.of(configuredSource).toAbsolutePath().normalize();
        if (source != null && !Files.isRegularFile(source)) {
            throw new IOException("The stream source must be a regular file");
        }

        Path directory = Files.createTempDirectory("approok-file-stream-");
        if (source == null) {
            source = createSample(directory.resolve("source.bin"));
        }
        Path destination = directory.resolve("destination.bin");

        long chunks = transfer(source, destination, chunkBytes);
        long mismatch = Files.mismatch(source, destination);
        if (mismatch != -1) {
            throw new IOException("Source and destination differ at byte offset " + mismatch);
        }

        System.out.printf("Transferred %d bytes in %d chunks%n", Files.size(destination), chunks);
        System.out.println("Stream transfer verified byte for byte");
    }

    private static Path createSample(Path path) throws IOException {
        // Include all byte values and a final chunk shorter than the default chunk size.
        byte[] sample = new byte[3 * DEFAULT_CHUNK_BYTES + 17];
        for (int index = 0; index < sample.length; index++) {
            sample[index] = (byte) index;
        }
        return Files.write(path, sample);
    }

    private static long transfer(Path source, Path destination, int chunkBytes) throws Exception {
        var input = new FileInputSource(source, false);
        try (AutoCloseable closeInput = () -> ExampleSupport.await(input.close())) {
            input.setInputBufferSize(chunkBytes);
            var output = new FileOutputTarget(destination, CHAIN_ID, false);
            // Joining starts the output target's deferred operations.
            ExampleSupport.await(Futures.join(output.init()));
            try (AutoCloseable closeOutput = () -> ExampleSupport.await(Futures.join(output.close()))) {
                long chunks = 0;
                while (input.readNextBuffer()) {
                    var buffer = input.buffer();
                    try {
                        var link = new ChainLink(buffer);
                        link.setChainInfo(new JsonObject().put("id", CHAIN_ID));
                        ExampleSupport.await(Futures.join(output.write(link)));
                        chunks++;
                    } finally {
                        buffer.release();
                    }
                }
                return chunks;
            }
        }
    }
}
