package com.approok.core.utils;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class HttpResponseBodyLimitsTest {
    @Test
    void cancelsAndRejectsAnOversizedBatchWithoutDeliveringItsBytes() {
        var downstream = new RecordingSubscriber();
        var upstream = new RecordingSubscription();
        var subscriber = HttpResponseBodyLimits.limiting(info -> downstream, 4).apply(null);
        subscriber.onSubscribe(upstream);
        downstream.subscription.request(2);
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[] {1, 2})));
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[] {3}), ByteBuffer.wrap(new byte[] {4, 5})));
        subscriber.onNext(List.of(ByteBuffer.wrap(new byte[] {6})));
        subscriber.onError(new IOException("late upstream failure"));
        subscriber.onComplete();

        var failure = assertThrows(ExecutionException.class, () -> subscriber.getBody().toCompletableFuture().get(2, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, failure.getCause());
        assertEquals(2, upstream.requested);
        assertEquals(1, upstream.cancellations);
        assertEquals(1, downstream.errors);
        assertArrayEquals(new byte[] {1, 2}, downstream.received.toByteArray());
    }

    @Test
    void forwardsUpstreamErrorsAndDownstreamCancellation() {
        var downstream = new RecordingSubscriber();
        var upstream = new RecordingSubscription();
        var subscriber = HttpResponseBodyLimits.limiting(info -> downstream, 2).apply(null);
        subscriber.onSubscribe(upstream);
        var original = new IOException("original failure");
        subscriber.onError(original);
        var failure = assertThrows(ExecutionException.class, () -> subscriber.getBody().toCompletableFuture().get(2, TimeUnit.SECONDS));
        assertSame(original, failure.getCause());
        assertEquals(0, upstream.cancellations);

        var cancelled = new RecordingSubscriber();
        var second = new RecordingSubscription();
        var response = HttpResponseBodyLimits.limiting(info -> cancelled, 2).apply(null);
        response.onSubscribe(second);
        cancelled.subscription.cancel();
        cancelled.subscription.cancel();
        response.onComplete();
        assertEquals(1, second.cancellations);
        assertFalse(cancelled.result.isDone());
    }

    @Test
    void supportsAnEmptyBodyAtZeroCapacityAndRejectsNegativeLimits() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> HttpResponseBodyLimits.limiting(HttpResponse.BodyHandlers.ofByteArray(), -1));
        var response = HttpResponseBodyLimits.limiting(HttpResponse.BodyHandlers.ofByteArray(), 0).apply(null);
        response.onSubscribe(new RecordingSubscription());
        response.onComplete();
        assertArrayEquals(new byte[0], response.getBody().toCompletableFuture().get(2, TimeUnit.SECONDS));
    }

    @Test
    void theSameHandlerBoundsEachLoopbackResponseIndependently() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/below", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 3);
                exchange.getResponseBody().write(new byte[] {1, 2, 3});
            }
        });
        server.createContext("/exact", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 4);
                exchange.getResponseBody().write(new byte[] {1, 2, 3, 4});
            }
        });
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            var handler = HttpResponseBodyLimits.limiting(HttpResponse.BodyHandlers.ofByteArray(), 4);
            assertArrayEquals(new byte[] {1, 2, 3}, client.send(request(server, "/below"), handler).body());
            assertArrayEquals(new byte[] {1, 2, 3, 4}, client.send(request(server, "/exact"), handler).body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void rejectsAChunkedOverflowAfterAnEarlierChunkWasDelivered() throws Exception {
        var downstream = new RecordingSubscriber(Long.MAX_VALUE);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 0);
                var output = exchange.getResponseBody();
                output.write(new byte[] {1, 2});
                output.flush();
                // Wait for delivery so the overflowing bytes arrive in a later batch.
                if (downstream.batches.tryAcquire(5, TimeUnit.SECONDS)) {
                    output.write(new byte[] {3, 4, 5});
                    output.flush();
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            var handler = HttpResponseBodyLimits.limiting(info -> downstream, 4);
            var response = client.sendAsync(request(server, "/"), handler);
            var failure = assertThrows(ExecutionException.class, () -> response.get(10, TimeUnit.SECONDS));
            var overflow = assertInstanceOf(IOException.class, failure.getCause());
            assertEquals("body exceeds capacity: 4", overflow.getMessage());
            assertArrayEquals(new byte[] {1, 2}, downstream.received.toByteArray());
            assertEquals(1, downstream.errors);
        } finally {
            server.stop(0);
        }
    }

    private static HttpRequest request(HttpServer server, String path) {
        var uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path);
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(5)).build();
    }

    private static final class RecordingSubscription implements Flow.Subscription {
        private long requested;
        private int cancellations;

        @Override
        public void request(long count) {
            requested += count;
        }

        @Override
        public void cancel() {
            cancellations++;
        }
    }

    private static final class RecordingSubscriber implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream received = new ByteArrayOutputStream();
        private final Semaphore batches = new Semaphore(0);
        private final long initialDemand;
        private Flow.Subscription subscription;
        private int errors;

        private RecordingSubscriber() {
            this(0);
        }

        private RecordingSubscriber(long initialDemand) {
            this.initialDemand = initialDemand;
        }

        @Override
        public CompletionStage<byte[]> getBody() {
            return result;
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            if (initialDemand > 0) {
                subscription.request(initialDemand);
            }
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                var view = buffer.duplicate();
                byte[] bytes = new byte[view.remaining()];
                view.get(bytes);
                received.writeBytes(bytes);
            }
            batches.release();
        }

        @Override
        public void onError(Throwable error) {
            errors++;
            result.completeExceptionally(error);
        }

        @Override
        public void onComplete() {
            result.complete(received.toByteArray());
        }
    }
}
