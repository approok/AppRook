package com.approok.examples.provider;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Random;
import java.util.UUID;

import com.approok.examples.support.ExampleSupport;
import com.approok.provider.core.objectstorage.MultipartUpload;
import com.approok.provider.core.objectstorage.ObjectStorageConnectionOptions;
import com.approok.provider.core.objectstorage.ObjectStorageProvider;
import com.approok.provider.s3.S3ObjectStorageProvider;

/**
 * Publishes a multipart object through AppRook on a local S3-compatible server,
 * downloads it, and compares the downloaded file byte for byte with the input.
 */
public final class S3MultipartExample {

    private static final String CONFIG = "/examples/provider/s3-multipart.json";
    private static final int PART_SIZE = 5 * 1024 * 1024;
    private static final int MAX_PARTS = 10_000;

    private S3MultipartExample() {
    }

    /**
     * Loads the server settings, generates a binary input file when no source is configured,
     * and waits for every part acknowledgment before completing the upload.
     *
     * @param args empty for bundled settings, or {@code -c --f <path>} for a JSON file
     * @throws Exception if settings, file I/O, an S3 operation or the byte comparison fails
     */
    public static void main(String[] args) throws Exception {
        var settings = ExampleSupport.readConfig(CONFIG, args);
        int port = settings.getInteger("port", 8333);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Use an S3 port between 1 and 65535");
        }
        var options = ObjectStorageConnectionOptions.s3Compatible(
                settings.getString("bucket", "approok-examples"), "us-east-1", URI.create("http://127.0.0.1:" + port),
                System.getenv("AWS_ACCESS_KEY_ID"), System.getenv("AWS_SECRET_ACCESS_KEY"));

        Path work = Files.createTempDirectory("approok-s3-multipart-");
        Path generated = work.resolve("source.bin");
        Path partFile = work.resolve("part.bin");
        Path downloaded = work.resolve("downloaded.bin");
        try (AutoCloseable removeWork = () -> Files.deleteIfExists(work);
                AutoCloseable removeGenerated = () -> Files.deleteIfExists(generated);
                AutoCloseable removePart = () -> Files.deleteIfExists(partFile);
                AutoCloseable removeDownload = () -> Files.deleteIfExists(downloaded)) {
            String configuredSource = settings.getString("source");
            Path source = configuredSource == null ? generateSource(generated) : Path.of(configuredSource);
            long inputSize = Files.size(source);
            if (!Files.isRegularFile(source) || inputSize <= PART_SIZE || inputSize > (long) MAX_PARTS * PART_SIZE) {
                throw new IllegalArgumentException("Use a regular file larger than 5 MiB and at most 50,000 MiB");
            }

            ObjectStorageProvider provider =
                    ExampleSupport.await(reply -> S3ObjectStorageProvider.open(options, null, reply));
            try (AutoCloseable closeProvider = () -> ExampleSupport.<Void>await(provider::close)) {
                String key = "approok/examples/multipart/" + UUID.randomUUID() + ".bin";
                // Completion can publish the object before its acknowledgment reaches the launcher.
                try (AutoCloseable deleteObject = () -> ExampleSupport.<Void>await(reply -> provider.delete(key, reply))) {
                    int parts = upload(provider, key, source, partFile);
                    ExampleSupport.<Void>await(reply -> provider.get(key, downloaded, reply));
                    long mismatch = Files.mismatch(source, downloaded);
                    if (mismatch != -1) {
                        throw new IllegalStateException("Downloaded file differs from the source at byte " + mismatch);
                    }
                    System.out.printf("S3 multipart verified: %d parts, %d bytes, files match byte for byte.%n",
                            parts, Files.size(downloaded));
                }
            }
        }
    }

    private static int upload(ObjectStorageProvider provider, String key, Path source, Path partFile) throws Exception {
        byte[] buffer = new byte[PART_SIZE];
        try (var input = Files.newInputStream(source)) {
            MultipartUpload upload = ExampleSupport.await(reply -> provider.beginMultipartUpload(key, reply));
            // After completion, abort has no effect. A failed upload discards its staged parts.
            try (AutoCloseable abortUnfinished = () -> ExampleSupport.<Void>await(upload::abort)) {
                int count = 0;
                int bytes;
                while ((bytes = input.readNBytes(buffer, 0, buffer.length)) != 0) {
                    int partNumber = ++count;
                    if (partNumber > MAX_PARTS) {
                        throw new IOException("The source grew beyond the multipart part limit");
                    }
                    try (var part = Files.newOutputStream(partFile)) {
                        part.write(buffer, 0, bytes);
                    }
                    ExampleSupport.<Void>await(reply -> upload.uploadPart(partNumber, partFile, reply));
                    System.out.printf("Uploaded part %d (%d bytes).%n", partNumber, bytes);
                }
                if (count < 2) {
                    throw new IOException("The source became too small for the multipart lesson");
                }
                ExampleSupport.<Void>await(upload::complete);
                return count;
            }
        }
    }

    private static Path generateSource(Path file) throws IOException {
        var random = new Random(42);
        byte[] block = new byte[64 * 1024];
        int remaining = 2 * PART_SIZE + 8192;
        try (var output = Files.newOutputStream(file)) {
            while (remaining > 0) {
                random.nextBytes(block);
                int bytes = Math.min(remaining, block.length);
                output.write(block, 0, bytes);
                remaining -= bytes;
            }
        }
        return file;
    }
}
