package com.approok.provider.s3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import com.approok.core.Context;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;
import com.approok.core.telemetry.TraceContext;
import com.approok.provider.core.objectstorage.MultipartUpload;
import com.approok.provider.core.objectstorage.ObjectMetadata;
import com.approok.provider.core.objectstorage.ObjectStorageConnectionOptions;
import com.approok.provider.core.objectstorage.ObjectStorageProvider;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.checksums.ResponseChecksumValidation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.ChecksumAlgorithm;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.NoSuchUploadException;

/** S3 adapter that performs file and network I/O on an owned, bounded worker. */
public final class S3ObjectStorageProvider implements ObjectStorageProvider {
    private static final int MAX_PENDING = 32;
    private static final int MAX_OPEN_UPLOADS = 8;
    private static final int MAX_PART_NUMBER = 10_000;
    private static final Duration DEFAULT_CLOSE_TIMEOUT = Duration.ofSeconds(30);

    private final S3Client client;
    private final String bucket;
    private final boolean awsChecksums;
    private final Duration closeTimeout;
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(MAX_PENDING), Thread.ofVirtual().name("approok-s3-worker").factory());
    private final Semaphore pending = new Semaphore(MAX_PENDING);
    private final Set<Upload> uploads = new HashSet<>();
    private final AtomicBoolean closing = new AtomicBoolean();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private volatile Context context;

    S3ObjectStorageProvider(S3Client client, String bucket, boolean awsChecksums, Context context,
                            Duration closeTimeout) {
        this.client = client;
        this.bucket = bucket;
        this.awsChecksums = awsChecksums;
        this.closeTimeout = closeTimeout;
        this.context = context;
    }

    /**
     * Configures a client. Credentials are checked when the first request reaches the endpoint.
     *
     * @param options the connection options for the provider
     * @param context the AppRook runtime context
     * @param handler the callback to invoke for this operation
     */
    public static void open(ObjectStorageConnectionOptions options, Context context,
                            Handler<AsyncResult<ObjectStorageProvider>> handler) {
        Objects.requireNonNull(options, "Object storage settings are required");
        Objects.requireNonNull(handler, "Object storage build handler is required");
        String trace = TraceContext.current();
        Thread.ofVirtual().name("approok-s3-open").start(() -> {
            AsyncResult<ObjectStorageProvider> result;
            try {
                result = Future.succeededFuture(new S3ObjectStorageProvider(
                        newClient(options), options.bucket(), options.endpoint() == null, context, DEFAULT_CLOSE_TIMEOUT));
            } catch (RuntimeException | LinkageError error) {
                result = Future.failedFuture(error);
            }
            deliver(context, trace, handler, result);
        });
    }

    private static S3Client newClient(ObjectStorageConnectionOptions options) {
        var builder = S3Client.builder().region(Region.of(options.region()))
                .httpClientBuilder(UrlConnectionHttpClient.builder()
                        .connectionTimeout(Duration.ofSeconds(10)).socketTimeout(Duration.ofSeconds(60)))
                .overrideConfiguration(value -> value.apiCallTimeout(Duration.ofMinutes(5))
                        .apiCallAttemptTimeout(Duration.ofMinutes(2)));
        if (options.endpoint() != null) {
            builder.endpointOverride(options.endpoint())
                    .credentialsProvider(StaticCredentialsProvider.create(
                            AwsBasicCredentials.create(options.accessKeyId(), options.secretAccessKey())))
                    .serviceConfiguration(S3Configuration.builder()
                            .pathStyleAccessEnabled(true).chunkedEncodingEnabled(false).build())
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .responseChecksumValidation(ResponseChecksumValidation.WHEN_REQUIRED);
        }
        return builder.build();
    }

    @Override
    public void put(String key, Path source, Handler<AsyncResult<Void>> handler) {
        submit(() -> {
            client.putObject(request -> request.bucket(bucket).key(requiredKey(key)), RequestBody.fromFile(source));
            return null;
        }, handler);
    }

    @Override
    public void get(String key, Path destination, Handler<AsyncResult<Void>> handler) {
        submit(() -> {
            download(requiredKey(key), destination.toAbsolutePath());
            return null;
        }, handler);
    }

    private void download(String key, Path destination) throws IOException {
        Path temporary = Files.createTempFile(destination.getParent(), ".approok-s3-", ".part");
        try {
            try (var output = Files.newOutputStream(temporary)) {
                client.getObject(request -> request.bucket(bucket).key(key), ResponseTransformer.toOutputStream(output));
            }
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException failure) {
            try {
                Files.deleteIfExists(temporary);
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    @Override
    public void head(String key, Handler<AsyncResult<ObjectMetadata>> handler) {
        submit(() -> {
            var result = client.headObject(request -> request.bucket(bucket).key(requiredKey(key)));
            return new ObjectMetadata(result.contentLength(), result.contentType());
        }, handler);
    }

    @Override
    public void delete(String key, Handler<AsyncResult<Void>> handler) {
        submit(() -> {
            client.deleteObject(request -> request.bucket(bucket).key(requiredKey(key)));
            return null;
        }, handler);
    }

    @Override
    public void beginMultipartUpload(String key, Handler<AsyncResult<MultipartUpload>> handler) {
        submit(() -> {
            if (uploads.size() >= MAX_OPEN_UPLOADS) {
                throw new RejectedExecutionException("Too many open S3 multipart uploads");
            }
            String validKey = requiredKey(key);
            var response = client.createMultipartUpload(request -> {
                request.bucket(bucket).key(validKey);
                if (awsChecksums) request.checksumAlgorithm(ChecksumAlgorithm.CRC32);
            });
            Upload upload = new Upload(validKey, response.uploadId());
            uploads.add(upload);
            return upload;
        }, handler);
    }

    private static String requiredKey(String key) {
        if (key == null || key.isEmpty()) throw new IllegalArgumentException("An object key is required");
        return key;
    }

    private <T> void submit(Callable<T> operation, Handler<AsyncResult<T>> handler) {
        Objects.requireNonNull(handler, "Object storage result handler is required");
        if (closing.get()) {
            handler.handle(Future.failedFuture(new IllegalStateException("S3 provider is closing")));
            return;
        }
        if (!pending.tryAcquire()) {
            handler.handle(Future.failedFuture(new RejectedExecutionException("S3 operation capacity is full")));
            return;
        }
        Context target = context;
        String trace = TraceContext.current();
        try {
            worker.execute(() -> {
                AsyncResult<T> result;
                try (var ignored = TraceContext.enter(trace)) {
                    result = Future.succeededFuture(operation.call());
                } catch (Exception | LinkageError failure) {
                    result = Future.failedFuture(failure);
                }
                deliver(target, trace, reply -> {
                    try {
                        handler.handle(reply);
                    } finally {
                        pending.release();
                    }
                }, result);
            });
        } catch (RejectedExecutionException rejected) {
            pending.release();
            handler.handle(Future.failedFuture(rejected));
        }
    }

    @Override
    public void close(Handler<AsyncResult<Void>> handler) {
        Objects.requireNonNull(handler, "Object storage close handler is required");
        String trace = TraceContext.current();
        if (closing.compareAndSet(false, true)) {
            closed.orTimeout(closeTimeout.toMillis(), TimeUnit.MILLISECONDS);
            worker.shutdown();
            Thread.ofVirtual().name("approok-s3-close").start(this::finishClose);
        }
        closed.whenComplete((value, error) -> deliver(null, trace, handler,
                error == null ? Future.succeededFuture() : Future.failedFuture(error)));
    }

    private void finishClose() {
        worker.close();
        RuntimeException failure = null;
        for (Upload upload : List.copyOf(uploads)) {
            try {
                upload.abortNow();
            } catch (RuntimeException abortFailure) {
                if (failure == null) failure = abortFailure;
                else failure.addSuppressed(abortFailure);
            }
        }
        try {
            client.close();
        } catch (RuntimeException closeFailure) {
            if (failure == null) failure = closeFailure;
            else failure.addSuppressed(closeFailure);
        }
        if (failure == null) closed.complete(null);
        else if (!closed.completeExceptionally(failure)) {
            System.getLogger(S3ObjectStorageProvider.class.getName())
                    .log(System.Logger.Level.WARNING, "S3 cleanup failed after the close deadline", failure);
        }
    }

    private static <T> void deliver(Context context, String trace, Handler<AsyncResult<T>> handler, AsyncResult<T> result) {
        Runnable callback = () -> {
            try (var ignored = TraceContext.enter(trace)) {
                handler.handle(result);
            } catch (RuntimeException error) {
                System.getLogger(S3ObjectStorageProvider.class.getName())
                        .log(System.Logger.Level.ERROR, "S3 result callback failed", error);
            }
        };
        if (context != null) {
            try {
                context.runOnContext(ignored -> callback.run());
                return;
            } catch (RejectedExecutionException ignored) {
                // The completed operation still has a result when its context stops.
            }
        }
        Thread.startVirtualThread(callback);
    }

    @Override
    public Context getContext() { return context; }

    @Override
    public void setContext(Context context) { this.context = context; }

    /**
     * Tracks a multipart upload and routes its operations through the owning provider.
     */
    private final class Upload implements MultipartUpload {
        private final String key;
        private final String id;
        private final TreeMap<Integer, CompletedPart> parts = new TreeMap<>();

        private Upload(String key, String id) {
            this.key = key;
            this.id = id;
        }

        @Override
        public void uploadPart(int partNumber, Path source, Handler<AsyncResult<Void>> handler) {
            submit(() -> {
                requireOpen();
                if (partNumber < 1 || partNumber > MAX_PART_NUMBER) {
                    throw new IllegalArgumentException("S3 part numbers must be between 1 and 10000");
                }
                var response = client.uploadPart(request -> {
                    request.bucket(bucket).key(key).uploadId(id).partNumber(partNumber);
                    if (awsChecksums) request.checksumAlgorithm(ChecksumAlgorithm.CRC32);
                }, RequestBody.fromFile(source));
                var part = CompletedPart.builder().partNumber(partNumber).eTag(response.eTag());
                if (awsChecksums) part.checksumCRC32(response.checksumCRC32());
                parts.put(partNumber, part.build());
                return null;
            }, handler);
        }

        @Override
        public void complete(Handler<AsyncResult<Void>> handler) {
            submit(() -> {
                requireOpen();
                if (parts.isEmpty() || parts.firstKey() != 1 || parts.lastKey() != parts.size()) {
                    throw new IllegalStateException("Upload consecutive parts starting at 1 before completing");
                }
                client.completeMultipartUpload(request -> request.bucket(bucket).key(key).uploadId(id)
                        .multipartUpload(body -> body.parts(parts.values())));
                finished();
                return null;
            }, handler);
        }

        @Override
        public void abort(Handler<AsyncResult<Void>> handler) {
            submit(() -> {
                abortNow();
                return null;
            }, handler);
        }

        private void abortNow() {
            if (!uploads.contains(this)) return;
            try {
                client.abortMultipartUpload(request -> request.bucket(bucket).key(key).uploadId(id));
            } catch (NoSuchUploadException ignored) {
                // S3 already removed this upload.
            }
            finished();
        }

        private void finished() {
            uploads.remove(this);
            parts.clear();
        }

        private void requireOpen() {
            if (!uploads.contains(this)) throw new IllegalStateException("The multipart upload has finished");
        }
    }
}
