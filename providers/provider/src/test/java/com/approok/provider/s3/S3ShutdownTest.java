package com.approok.provider.s3;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.provider.core.objectstorage.MultipartUpload;
import com.approok.provider.core.objectstorage.ObjectMetadata;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;

class S3ShutdownTest {

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aWaitingApplicationCallbackDoesNotOwnTheIoWorker(boolean rejectContext) throws Exception {
        Context context = rejectContext ? rejectingContext() : null;
        var callbackEntered = new CountDownLatch(1);
        var releaseCallback = new CountDownLatch(1);
        var sdkClosed = new CountDownLatch(1);
        var callbackReturned = new CompletableFuture<AsyncResult<ObjectMetadata>>();
        var provider = new S3ObjectStorageProvider(client(method -> switch (method) {
            case "headObject" -> metadata();
            case "close" -> { sdkClosed.countDown(); yield null; }
            default -> throw new AssertionError(method);
        }), "test-bucket", false, context, Duration.ofSeconds(3));
        try {
            provider.head("one", result -> {
                callbackEntered.countDown();
                waitFor(releaseCallback);
                callbackReturned.complete(result);
            });
            waitFor(callbackEntered);
            var second = new CompletableFuture<AsyncResult<ObjectMetadata>>();
            provider.head("two", second::complete);
            assertTrue(second.get(2, TimeUnit.SECONDS).succeeded(), "A waiting callback cannot stall the next SDK call");

            var close = new CompletableFuture<AsyncResult<Void>>();
            provider.close(close::complete);
            assertTrue(close.get(2, TimeUnit.SECONDS).succeeded(), "Close need not wait for application callbacks");
            waitFor(sdkClosed);
            assertFalse(callbackReturned.isDone());
        } finally {
            releaseCallback.countDown();
            var finalClose = new CompletableFuture<AsyncResult<Void>>();
            provider.close(finalClose::complete);
            finalClose.get(5, TimeUnit.SECONDS);
            if (context != null) {
                context.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
                context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
            }
        }
        assertTrue(callbackReturned.get(5, TimeUnit.SECONDS).succeeded());
    }

    @Test
    void closeTimesOutWithoutClosingTheClientUnderAnActiveRequest() throws Exception {
        var requestStarted = new CountDownLatch(1);
        var releaseRequest = new CountDownLatch(1);
        var sdkClosed = new CountDownLatch(1);
        var provider = new S3ObjectStorageProvider(client(method -> switch (method) {
            case "headObject" -> { requestStarted.countDown(); waitFor(releaseRequest); yield metadata(); }
            case "close" -> { sdkClosed.countDown(); yield null; }
            default -> throw new AssertionError(method);
        }), "test-bucket", false, null, Duration.ofMillis(200));
        var request = new CompletableFuture<AsyncResult<ObjectMetadata>>();
        var close = new CompletableFuture<AsyncResult<Void>>();
        var callbacks = new AtomicInteger();
        provider.head("object", request::complete);
        try {
            waitFor(requestStarted);
            provider.close(result -> {
                callbacks.incrementAndGet();
                close.complete(result);
            });
            assertInstanceOf(TimeoutException.class, close.get(3, TimeUnit.SECONDS).cause());
            assertEquals(1, sdkClosed.getCount(), "The timed-out close cannot take the client's active lease");
            assertFalse(request.isDone());
        } finally {
            releaseRequest.countDown();
        }
        assertTrue(request.get(5, TimeUnit.SECONDS).succeeded());
        waitFor(sdkClosed);
        var repeated = new CompletableFuture<AsyncResult<Void>>();
        provider.close(repeated::complete);
        assertInstanceOf(TimeoutException.class, repeated.get(5, TimeUnit.SECONDS).cause());
        assertEquals(1, callbacks.get());
    }

    @Test
    void theCloseDeadlineAlsoCoversRemoteAbort() throws Exception {
        var abortStarted = new CountDownLatch(1);
        var releaseAbort = new CountDownLatch(1);
        var sdkClosed = new CountDownLatch(1);
        var provider = new S3ObjectStorageProvider(client(method -> switch (method) {
            case "createMultipartUpload" -> CreateMultipartUploadResponse.builder().uploadId("upload").build();
            case "abortMultipartUpload" -> {
                abortStarted.countDown();
                waitFor(releaseAbort);
                yield AbortMultipartUploadResponse.builder().build();
            }
            case "close" -> { sdkClosed.countDown(); yield null; }
            default -> throw new AssertionError(method);
        }), "test-bucket", false, null, Duration.ofMillis(200));
        var upload = new CompletableFuture<AsyncResult<MultipartUpload>>();
        var close = new CompletableFuture<AsyncResult<Void>>();
        try {
            provider.beginMultipartUpload("staged", upload::complete);
            assertTrue(upload.get(5, TimeUnit.SECONDS).succeeded());
            provider.close(close::complete);
            waitFor(abortStarted);
            assertInstanceOf(TimeoutException.class, close.get(3, TimeUnit.SECONDS).cause());
            assertEquals(1, sdkClosed.getCount());
        } finally {
            releaseAbort.countDown();
        }
        waitFor(sdkClosed);
    }

    private static Context rejectingContext() {
        var config = new AppRookConfig();
        config.setContextThreadCount(1);
        config.setWorkerThreadCount(1);
        return new Context(config) {
            @Override
            public void runOnContext(Handler<Void> handler) {
                throw new RejectedExecutionException("test context stopped");
            }
        };
    }

    private static S3Client client(Function<String, Object> methods) {
        return (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(), new Class<?>[]{S3Client.class},
                (proxy, method, args) -> methods.apply(method.getName()));
    }

    private static HeadObjectResponse metadata() {
        return HeadObjectResponse.builder().contentLength(1L).build();
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Controlled test operation did not complete");
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }
}
