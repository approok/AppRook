package com.approok.provider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.objectstorage.MultipartUpload;
import com.approok.provider.core.objectstorage.ObjectMetadata;
import com.approok.provider.core.objectstorage.ObjectStorageConnectionOptions;
import com.approok.provider.core.objectstorage.ObjectStorageProvider;
import com.approok.provider.core.sql.types.ConnectionType;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class S3ObjectStorageIT {
    private static final int MIB = 1024 * 1024;

    @TempDir Path files;
    private final String prefix = "approok-s3-it/" + UUID.randomUUID() + "/";
    private ObjectStorageConnectionOptions options;
    private ObjectStorageProvider provider;
    private S3Client observer;
    private String bucket;
    private boolean ownsBucket;
    private boolean ready;

    @BeforeAll
    void start() {
        String backend = System.getProperty("approok.it.s3.backend", "");
        String region = backend.equals("aws") ? env("AWS_REGION") : "us-east-1";
        var builder = S3Client.builder().region(Region.of(region)).httpClientBuilder(UrlConnectionHttpClient.builder());
        switch (backend) {
            case "aws" -> {
                assertTrue("true".equalsIgnoreCase(System.getenv("AWS_IGNORE_CONFIGURED_ENDPOINT_URLS")),
                        "Disable configured endpoint overrides for the real AWS run");
                bucket = env("APPROOK_IT_AWS_S3_BUCKET");
                options = ObjectStorageConnectionOptions.aws(bucket, region);
            }
            case "ceph", "rustfs" -> {
                boolean local = backend.equals("rustfs");
                String settings = local ? "APPROOK_IT_RUSTFS_" : "APPROOK_IT_CEPH_S3_";
                URI endpoint = URI.create(env(settings + "ENDPOINT"));
                if (local) {
                    assertEquals("127.0.0.1", endpoint.getHost(), "Use the disposable loopback RustFS endpoint");
                }
                bucket = local ? "approok-rustfs-" + UUID.randomUUID() : env(settings + "BUCKET");
                var access = env(settings + "ACCESS_KEY");
                var secret = env(settings + "SECRET_KEY");
                options = ObjectStorageConnectionOptions.s3Compatible(bucket, region, endpoint, access, secret);
                builder.endpointOverride(endpoint).forcePathStyle(true)
                        .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(access, secret)));
            }
            case "moto" -> {
                URI endpoint = URI.create(env("AWS_ENDPOINT_URL_S3"));
                assertEquals("127.0.0.1", endpoint.getHost(), "Use the disposable loopback Moto endpoint");
                bucket = "approok-moto-" + UUID.randomUUID();
                options = ObjectStorageConnectionOptions.aws(bucket, region);
            }
            default -> throw new IllegalArgumentException("Set -Dapprook.it.s3.backend=aws, ceph, rustfs or moto");
        }
        observer = builder.build();
        if (backend.equals("moto") || backend.equals("rustfs")) {
            observer.createBucket(request -> request.bucket(bucket));
            ownsBucket = true;
            if (backend.equals("rustfs")) {
                var invalid = AwsBasicCredentials.create(options.accessKeyId(), UUID.randomUUID().toString());
                try (var rejected = builder.credentialsProvider(StaticCredentialsProvider.create(invalid)).build()) {
                    var failure = assertThrows(S3Exception.class, () -> rejected.headBucket(request -> request.bucket(bucket)));
                    assertEquals(403, failure.statusCode(), "The local bucket must reject an invalid signature");
                }
            }
        } else {
            observer.headBucket(request -> request.bucket(bucket));
            if (backend.equals("aws")) {
                assertNull(observer.getBucketVersioning(request -> request.bucket(bucket)).status(),
                        "Use a dedicated AWS test bucket with versioning disabled");
            }
        }
        ready = true;
        System.out.println("S3 integration backend: " + backend);
    }

    @BeforeEach
    void buildProvider() throws Exception {
        provider = success(DataSourceProviderBuilder.objectStorageProvider()
                .setConnectionType(ConnectionType.S3).setConnectionOptions(options)::build);
    }

    @AfterEach
    void closeProvider() throws Exception {
        if (provider != null) success(provider::close);
        provider = null;
    }

    @AfterAll
    void cleanObjects() {
        if (observer == null) return;
        try {
            if (!ready && !ownsBucket) return;
            for (var object : observer.listObjectsV2Paginator(request -> request.bucket(bucket).prefix(prefix)).contents()) {
                observer.deleteObject(request -> request.bucket(bucket).key(object.key()));
            }
            for (var upload : observer.listMultipartUploadsPaginator(request -> request.bucket(bucket).prefix(prefix)).uploads()) {
                observer.abortMultipartUpload(request -> request.bucket(bucket).key(upload.key()).uploadId(upload.uploadId()));
            }
            if (ownsBucket) observer.deleteBucket(request -> request.bucket(bucket));
        } finally {
            observer.close();
        }
    }

    @Test
    void streamsFilesAndReportsMetadataThroughTheBuilder() throws Exception {
        String key = prefix + "data+file ç.bin";
        Path source = writePart("source.bin", 12 * MIB);
        Path target = files.resolve("target.bin");
        Files.writeString(target, "old destination");
        S3ObjectStorageIT.<Void>success(handler -> provider.put(key, source, handler));
        ObjectMetadata info = success(handler -> provider.head(key, handler));
        assertEquals(Files.size(source), info.contentLength());
        S3ObjectStorageIT.<Void>success(handler -> provider.get(key, target, handler));
        assertEquals(-1L, Files.mismatch(source, target));
        S3ObjectStorageIT.<Void>success(handler -> provider.delete(key, handler));
        assertMissingObject(key);
    }

    @Test
    void aNewProviderReadsTheReplacementObject() throws Exception {
        String key = prefix + "overwrite";
        Path source = Files.writeString(files.resolve("value.txt"), "first");
        S3ObjectStorageIT.<Void>success(handler -> provider.put(key, source, handler));
        Files.writeString(source, "replacement");
        S3ObjectStorageIT.<Void>success(handler -> provider.put(key, source, handler));
        closeProvider();
        buildProvider();
        Path target = files.resolve("read-back.txt");
        S3ObjectStorageIT.<Void>success(handler -> provider.get(key, target, handler));
        assertEquals("replacement", Files.readString(target));
    }

    @Test
    void downloadErrorsPreserveAnExistingDestination() throws Exception {
        Path target = Files.writeString(files.resolve("target.bin"), "existing contents");
        AsyncResult<Void> failed = await(handler -> provider.get(prefix + "missing", target, handler));
        assertTrue(failed.failed());
        assertEquals("existing contents", Files.readString(target));
        try (var entries = Files.list(files)) {
            assertEquals(1, entries.count(), "A failed download must remove its temporary file");
        }
    }

    @Test
    void abortRemovesAStoredPartAndKeepsTheKeyUnpublished() throws Exception {
        String key = prefix + "aborted";
        Path part = writePart("part.bin", 6 * MIB);
        MultipartUpload upload = success(handler -> provider.beginMultipartUpload(key, handler));
        S3ObjectStorageIT.<Void>success(handler -> upload.uploadPart(1, part, handler));
        String uploadId = onlyUploadId(key);
        var stored = observer.listParts(request -> request.bucket(bucket).key(key).uploadId(uploadId)).parts();
        assertEquals(1, stored.size());
        assertEquals(Files.size(part), stored.getFirst().size());
        success(upload::abort);
        success(upload::abort);
        assertNoUploads(key);
        assertMissingObject(key);
        assertTrue(S3ObjectStorageIT.<Void>await(handler -> upload.uploadPart(2, part, handler)).failed());
    }

    @Test
    void completesMultipartFilesInPartNumberOrder() throws Exception {
        String key = prefix + "completed";
        Path first = writePart("first.bin", 6 * MIB);
        Path last = Files.writeString(files.resolve("last.bin"), "final part");
        Path expected = files.resolve("expected.bin");
        try (var output = Files.newOutputStream(expected)) {
            Files.copy(first, output);
            Files.copy(last, output);
        }
        MultipartUpload upload = success(handler -> provider.beginMultipartUpload(key, handler));
        S3ObjectStorageIT.<Void>success(handler -> upload.uploadPart(2, last, handler));
        S3ObjectStorageIT.<Void>success(handler -> upload.uploadPart(1, first, handler));
        success(upload::complete);
        assertNoUploads(key);
        Path downloaded = files.resolve("downloaded.bin");
        S3ObjectStorageIT.<Void>success(handler -> provider.get(key, downloaded, handler));
        assertEquals(-1L, Files.mismatch(expected, downloaded));
    }

    @Test
    void concurrentCloseReportsRemoteAbortAndRejectsNewWork() throws Exception {
        String key = prefix + "close-abort";
        MultipartUpload upload = success(handler -> provider.beginMultipartUpload(key, handler));
        Path part = writePart("close.bin", 6 * MIB);
        S3ObjectStorageIT.<Void>success(handler -> upload.uploadPart(1, part, handler));
        assertFalse(onlyUploadId(key).isBlank());
        var first = new CompletableFuture<AsyncResult<Void>>();
        var second = new CompletableFuture<AsyncResult<Void>>();
        provider.close(first::complete);
        provider.close(second::complete);
        assertTrue(first.get(30, TimeUnit.SECONDS).succeeded());
        assertTrue(second.get(30, TimeUnit.SECONDS).succeeded());
        assertNoUploads(key);
        assertMissingObject(key);
        assertTrue(S3ObjectStorageIT.<ObjectMetadata>await(handler -> provider.head(key, handler)).failed());
    }

    @Test
    void boundsPendingResultsAndResumesOnTheContextAfterDelivery() throws Exception {
        String key = prefix + "capacity-object";
        Path source = Files.writeString(files.resolve("small.txt"), "capacity probe");
        S3ObjectStorageIT.<Void>success(handler -> provider.put(key, source, handler));
        var config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        Context context = new Context(config) { };
        var blocking = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var replies = new ArrayList<CompletableFuture<AsyncResult<ObjectMetadata>>>();
        provider.setContext(context);
        try {
            context.runOnContext(ignored -> {
                blocking.countDown();
                try {
                    release.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
            assertTrue(blocking.await(5, TimeUnit.SECONDS));
            for (int i = 0; i < 32; i++) {
                var result = new CompletableFuture<AsyncResult<ObjectMetadata>>();
                replies.add(result);
                provider.head(key, result::complete);
                assertFalse(result.isDone(), "Accepted callbacks wait for their Context");
            }
            AsyncResult<ObjectMetadata> overflow = await(handler -> provider.head(key, handler));
            assertInstanceOf(RejectedExecutionException.class, overflow.cause());
            release.countDown();
            for (var result : replies) {
                assertTrue(result.get(30, TimeUnit.SECONDS).succeeded());
            }
            var callbackThread = new CompletableFuture<Thread>();
            ObjectMetadata next = success(handler -> provider.head(key, result -> {
                callbackThread.complete(Thread.currentThread());
                handler.handle(result);
            }));
            assertEquals(Files.size(source), next.contentLength());
            assertTrue(context.getContextEventLoopGroup().next()
                    .inEventLoop(callbackThread.get(5, TimeUnit.SECONDS)));
        } finally {
            release.countDown();
            provider.setContext(null);
            context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
        }
    }

    private String onlyUploadId(String key) {
        var uploads = observer.listMultipartUploads(request -> request.bucket(bucket).prefix(key)).uploads();
        assertEquals(1, uploads.size());
        assertEquals(key, uploads.getFirst().key());
        return uploads.getFirst().uploadId();
    }

    private void assertNoUploads(String key) {
        assertTrue(observer.listMultipartUploads(request -> request.bucket(bucket).prefix(key)).uploads().isEmpty());
    }

    private void assertMissingObject(String key) {
        var failure = assertThrows(S3Exception.class,
                () -> observer.headObject(request -> request.bucket(bucket).key(key)));
        assertEquals(404, failure.statusCode());
    }

    private Path writePart(String name, int size) throws Exception {
        byte[] bytes = new byte[size];
        new Random(size).nextBytes(bytes);
        return Files.write(files.resolve(name), bytes);
    }

    private static String env(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing " + name);
        return value;
    }

    private static <T> AsyncResult<T> await(Consumer<Handler<AsyncResult<T>>> action) throws Exception {
        var future = new CompletableFuture<AsyncResult<T>>();
        action.accept(future::complete);
        return future.get(30, TimeUnit.SECONDS);
    }

    private static <T> T success(Consumer<Handler<AsyncResult<T>>> action) throws Exception {
        AsyncResult<T> result = await(action);
        assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
        return result.result();
    }
}
