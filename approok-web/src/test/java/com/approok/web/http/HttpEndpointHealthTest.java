package com.approok.web.http;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import io.netty.handler.codec.http.HttpScheme;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.approok.web.http.HttpEndpointHealth.Status.*;

class HttpEndpointHealthTest {
    private final AtomicLong clock = new AtomicLong();
    private final HttpEndpoint endpoint = new HttpEndpoint(HttpScheme.HTTP, "127.0.0.1", 8080);
    private final HttpEndpointHealth health = new HttpEndpointHealth(2, 100, clock::get);
    private void advance() { clock.addAndGet(TimeUnit.MILLISECONDS.toNanos(100)); }
    private void open() { health.tryAcquire(endpoint).failed(); health.tryAcquire(endpoint).failed(); }

    @Test void countsConsecutiveTransportFailuresAndResetsOnCompletedResponse() {
        health.tryAcquire(endpoint).failed();
        health.tryAcquire(endpoint).cancelled();
        assertEquals(1, health.snapshot(endpoint).consecutiveFailures());
        health.tryAcquire(endpoint).succeeded();
        assertEquals(0, health.snapshot(endpoint).consecutiveFailures());
        open();
        assertEquals(OPEN, health.snapshot(endpoint).status());
        assertEquals(100, health.snapshot(endpoint).retryAfterMillis());
        assertNull(health.tryAcquire(endpoint));
        assertFalse(health.isAvailable(endpoint));
    }

    @Test void recoveryAllowsOnlyOneConcurrentProbeAndReopensOnFailure() throws Exception {
        assertEquals(HttpEndpointHealth.Admission.READY, health.admission(endpoint));
        open();
        assertEquals(HttpEndpointHealth.Admission.BLOCKED, health.admission(endpoint));
        advance();
        assertTrue(health.isAvailable(endpoint));
        assertEquals(HttpEndpointHealth.Admission.PROBE_ELIGIBLE, health.admission(endpoint));
        assertEquals(HttpEndpointHealth.Admission.PROBE_ELIGIBLE, health.admission(endpoint));
        try (ExecutorService workers = Executors.newFixedThreadPool(8)) {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<HttpEndpointHealth.Permit>> attempts = new ArrayList<>();
            for (int i = 0; i < 64; i++) attempts.add(workers.submit(() -> {
                start.await(); return health.tryAcquire(endpoint);
            }));
            start.countDown();
            List<HttpEndpointHealth.Permit> probes = new ArrayList<>();
            for (var attempt : attempts) { var permit = attempt.get(2, TimeUnit.SECONDS); if (permit != null) probes.add(permit); }
            assertEquals(1, probes.size());
            assertEquals(HALF_OPEN, health.snapshot(endpoint).status());
            assertFalse(health.isAvailable(endpoint));
            assertEquals(HttpEndpointHealth.Admission.BLOCKED, health.admission(endpoint));
            probes.getFirst().failed();
            assertEquals(100, health.snapshot(endpoint).retryAfterMillis());
            assertNull(health.tryAcquire(endpoint));
            advance(); health.tryAcquire(endpoint).succeeded();
            assertEquals(CLOSED, health.snapshot(endpoint).status());
            assertEquals(0, health.snapshot(endpoint).consecutiveFailures());
            assertNotNull(health.tryAcquire(endpoint));
        }
    }

    @Test void oldResponsesAndDuplicateOutcomesCannotCloseOrReopenNewCircuit() {
        var oldSuccess = health.tryAcquire(endpoint);
        var oldFailure = health.tryAcquire(endpoint);
        open(); oldSuccess.succeeded();
        assertEquals(OPEN, health.snapshot(endpoint).status());
        advance(); var probe = health.tryAcquire(endpoint);
        oldFailure.failed(); oldSuccess.succeeded();
        assertEquals(HALF_OPEN, health.snapshot(endpoint).status());
        probe.succeeded(); probe.failed();
        assertEquals(CLOSED, health.snapshot(endpoint).status());
        assertEquals(0, health.snapshot(endpoint).consecutiveFailures());
    }

    @Test void cancelledProbeFreesSlotWithoutAddingFailureOrAnotherDelay() {
        open(); advance(); var probe = health.tryAcquire(endpoint);
        probe.cancelled(); probe.failed();
        assertEquals(2, health.snapshot(endpoint).consecutiveFailures());
        assertTrue(health.isAvailable(endpoint));
        health.tryAcquire(endpoint).succeeded();
        assertEquals(CLOSED, health.snapshot(endpoint).status());
    }

    @Test void endpointIdentitySharesHealthAndPruningIgnoresLateOutcomes() {
        var late = health.tryAcquire(endpoint);
        open();
        assertFalse(health.isAvailable(new HttpEndpoint(HttpScheme.HTTP, "127.0.0.1", 8080)));
        var other = new HttpEndpoint(HttpScheme.HTTPS, "127.0.0.1", 8080);
        health.tryAcquire(other).failed();
        assertTrue(health.isAvailable(other));
        health.retainEndpoints(Set.of(other));
        late.failed();
        assertEquals(0, health.snapshot(endpoint).consecutiveFailures());
        assertEquals(1, health.snapshot(other).consecutiveFailures());
    }
}
