package com.approok.core.async;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CompletedFutureTest {
    @Test void completedSuccessNotifiesEveryLateListenerIncludingNull() {
        Future<String> value = Future.succeededFuture("ready");
        AtomicInteger callbacks = new AtomicInteger();
        assertTrue(value.isComplated());
        value.onComplete(result -> { assertTrue(result.succeeded()); assertEquals("ready", result.result()); callbacks.incrementAndGet(); });
        value.onSuccess(result -> { assertEquals("ready", result); callbacks.incrementAndGet(); });
        value.onFailure(failure -> fail("Successful future called failure listener"));
        Future.<Void>succeededFuture().onSuccess(result -> { assertNull(result); callbacks.incrementAndGet(); });
        assertEquals(3, callbacks.get());
    }
    @Test void completedFailureNotifiesEveryLateListener() {
        IllegalStateException failure = new IllegalStateException("not drained");
        Future<Void> value = Future.failedFuture(failure);
        AtomicInteger callbacks = new AtomicInteger();
        assertTrue(value.isComplated());
        value.onComplete(result -> { assertTrue(result.failed()); assertSame(failure, result.cause()); callbacks.incrementAndGet(); });
        value.onFailure(result -> { assertSame(failure, result); callbacks.incrementAndGet(); });
        value.onSuccess(result -> fail("Failed future called success listener"));
        Future.failedFuture("failure").onFailure(result -> { assertEquals("failure", result.getMessage()); callbacks.incrementAndGet(); });
        assertEquals(3, callbacks.get());
    }
}
