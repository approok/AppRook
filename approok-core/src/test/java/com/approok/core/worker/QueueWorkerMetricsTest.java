package com.approok.core.worker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.function.BiPredicate;

import com.approok.cache.Cache;
import com.approok.core.type.QueueEntryStatus;
import org.junit.jupiter.api.Test;

class QueueWorkerMetricsTest {
    @Test
    void samplesCurrentStatesInTheStandardCache() {
        var store = new Cache<QueueEntryImpl>(null, null);
        var queue = QueueWorkerCache.of(store);
        var waiting = storeEntry(store, QueueEntryStatus.NEW);
        var running = storeEntry(store, QueueEntryStatus.IN_PROCESS);
        storeEntry(store, QueueEntryStatus.FINISHED);
        storeEntry(store, QueueEntryStatus.FAILED);
        storeEntry(store, null);
        queue.getNumberOfFinished().set(14);
        queue.getNumberOfFailed().set(2);
        var metrics = new QueueWorkerMetrics<>(queue, 100);
        metrics.setStartTime(1_000);

        metrics.sample(1_100);
        var first = metrics.getLoadInfo();
        assertEquals(1, first.getNumberOfNewEntries());
        assertEquals(1, first.getNumberOfInProcessEntries());
        assertEquals(14, first.getNumberOfFinishedEntries());
        assertEquals(2, first.getNumberOfFailedEntries());
        assertEquals(1_100, first.getTime());

        // The worker changes an entry in place, and a release removes it directly from the store.
        waiting.setStatus(QueueEntryStatus.IN_PROCESS);
        queue.remove(running);
        metrics.sample(2_100);
        assertEquals(0, metrics.getLoadInfo().getNumberOfNewEntries());
        assertEquals(1, metrics.getLoadInfo().getNumberOfInProcessEntries());
        assertEquals(2, metrics.getMax());
    }

    @Test
    void preservesCountsProvidedByCustomQueueWorkerCaches() {
        var queue = new QueueWorkerCache<QueueEntryImpl>() {
            @Override public int getSize(QueueEntryStatus status) {
                return switch (status) {
                    case NEW -> 7;
                    case IN_PROCESS -> 3;
                    default -> 0;
                };
            }
        };
        queue.setCache(new Cache<QueueEntryImpl>(null, null));
        var metrics = new QueueWorkerMetrics<>(queue, 100);

        metrics.sample(metrics.getStartTime() + 100);
        assertEquals(7, metrics.getLoadInfo().getNumberOfNewEntries());
        assertEquals(3, metrics.getLoadInfo().getNumberOfInProcessEntries());
    }

    @Test
    void honorsFilteredLocalQueriesInCustomCaches() {
        var store = new Cache<QueueEntryImpl>(null, null) {
            @Override public List<Map.Entry<Object, QueueEntryImpl>> localQuery(
                    BiPredicate<Object, QueueEntryImpl> filter) {
                return super.localQuery((key, value) -> "visible".equals(value.getVal()) && filter.test(key, value));
            }
        };
        storeEntry(store, QueueEntryStatus.NEW).setVal("visible");
        storeEntry(store, QueueEntryStatus.NEW);
        storeEntry(store, QueueEntryStatus.IN_PROCESS);
        var metrics = new QueueWorkerMetrics<>(QueueWorkerCache.of(store), 100);

        metrics.sample(metrics.getStartTime() + 100);
        assertEquals(1, metrics.getLoadInfo().getNumberOfNewEntries());
        assertEquals(0, metrics.getLoadInfo().getNumberOfInProcessEntries());
    }

    @Test
    void rateWaitsForOneSecondAndCountsAdmissionsWithoutAddingBacklogAgain() {
        var store = new Cache<QueueEntryImpl>(null, null);
        storeEntry(store, QueueEntryStatus.NEW);
        storeEntry(store, QueueEntryStatus.NEW);
        storeEntry(store, QueueEntryStatus.IN_PROCESS);
        var metrics = new QueueWorkerMetrics<>(QueueWorkerCache.of(store), 100);
        metrics.setStartTime(10_000);

        metrics.sample(10_100);
        assertEquals(0.0, metrics.getAvarage());
        assertEquals(2, metrics.getLoadInfo().getNumberOfNewEntries());
        metrics.sample(11_000);
        assertEquals(0.0, metrics.getAvarage(), "Existing backlog did not arrive during this observation");

        metrics.getTotalFromStart().set(4);
        metrics.sample(9_999);
        assertEquals(0.0, metrics.getAvarage(), "A backwards wall clock must not produce an invalid rate");
        metrics.sample(11_500);
        assertEquals(2.67, metrics.getAvarage());
        assertEquals(2.67, metrics.toJson().getDouble("avarage"));
    }

    private static QueueEntryImpl storeEntry(Cache<QueueEntryImpl> cache, QueueEntryStatus status) {
        var entry = new QueueEntryImpl();
        entry.setStatus(status);
        cache.store().put(entry.getId(), entry);
        return entry;
    }
}
