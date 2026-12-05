package com.approok.core.utils;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Flow;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounds a Java HTTP client's response body before forwarding it to the body consumer. */
public final class HttpResponseBodyLimits {
    private HttpResponseBodyLimits() {
    }

    /**
     * Wraps a handler so each response has its own byte limit. A body that exceeds the limit
     * cancels the upstream subscription and fails with an {@link IOException}.
     *
     * @param downstream handler that decodes the accepted body
     * @param capacity maximum body size in bytes
     * @param <T> body result type
     * @return a bounded handler
     */
    public static <T> HttpResponse.BodyHandler<T> limiting(HttpResponse.BodyHandler<T> downstream, long capacity) {
        Objects.requireNonNull(downstream, "downstream");
        if (capacity < 0) {
            throw new IllegalArgumentException("capacity must not be negative: " + capacity);
        }
        return response -> new LimitedSubscriber<>(downstream.apply(response), capacity);
    }

    private static final class LimitedSubscriber<T> implements HttpResponse.BodySubscriber<T> {
        private final HttpResponse.BodySubscriber<T> downstream;
        private final long capacity;
        private final AtomicBoolean done = new AtomicBoolean();
        private Flow.Subscription upstream;
        private long remaining;

        private LimitedSubscriber(HttpResponse.BodySubscriber<T> downstream, long capacity) {
            this.downstream = Objects.requireNonNull(downstream, "downstream");
            this.capacity = capacity;
            remaining = capacity;
        }

        @Override
        public CompletionStage<T> getBody() {
            return downstream.getBody();
        }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            Objects.requireNonNull(subscription, "subscription");
            if (upstream != null || done.get()) {
                subscription.cancel();
                return;
            }
            upstream = subscription;
            downstream.onSubscribe(new Flow.Subscription() {
                @Override
                public void request(long count) {
                    if (!done.get()) subscription.request(count);
                }

                @Override
                public void cancel() {
                    if (done.compareAndSet(false, true)) subscription.cancel();
                }
            });
        }

        @Override
        public void onNext(List<ByteBuffer> buffers) {
            if (done.get()) return;
            for (ByteBuffer buffer : buffers) {
                int bytes = buffer.remaining();
                if (bytes > remaining) {
                    if (done.compareAndSet(false, true)) {
                        try {
                            downstream.onError(new IOException("body exceeds capacity: " + capacity));
                        } finally {
                            upstream.cancel();
                        }
                    }
                    return;
                }
                remaining -= bytes;
            }
            if (!done.get()) downstream.onNext(buffers);
        }

        @Override
        public void onError(Throwable failure) {
            if (done.compareAndSet(false, true)) downstream.onError(failure);
        }

        @Override
        public void onComplete() {
            if (done.compareAndSet(false, true)) downstream.onComplete();
        }
    }
}
