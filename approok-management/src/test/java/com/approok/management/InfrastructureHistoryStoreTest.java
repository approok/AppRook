package com.approok.management;

import static com.approok.management.ResourceHistoryStore.Metric.CACHE_ENTRIES;
import static com.approok.management.ResourceHistoryStore.Metric.QUEUE_WAITING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.cache.InfrastructureHistorySampler.Kind;
import com.approok.cache.InfrastructureHistorySampler.Placement;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.type.CacheMode;
import com.approok.management.ResourceHistoryStore.GaugeReading;
import com.approok.management.ResourceHistoryStore.InfrastructureInput;
import com.approok.management.ResourceHistoryStore.InfrastructureResource;

class InfrastructureHistoryStoreTest {
    private static final long BASE = 1_800_000_000_000L;

    @Test
    void distinguishesZeroAndAbsenceAndRetainsWeightedRollupsAcrossRestart(@TempDir Path directory) throws Exception {
        var queue = new InfrastructureResource("queue", "orders-runtime", "orders", "inbox", Kind.QUEUE, CacheMode.LOCAL, Placement.LOCAL);
        var zero = new GaugeReading(1, BASE + 10, Map.of(QUEUE_WAITING, 0.0), false);
        var peak = new GaugeReading(2, BASE + 1020, Map.of(QUEUE_WAITING, 9.0), true);
        var last = new GaugeReading(3, BASE + 1600, Map.of(QUEUE_WAITING, 4.0), false);
        var batch = new InfrastructureInput(queue, 1000, List.of(zero, peak, last));
        try (var store = new ResourceHistoryStore(policy(directory, 4), "infra")) {
            assertTrue(store.ingestInfrastructure(List.of(batch, batch), BASE + 2100));
            var fine = store.query(queue.id(), BASE, BASE + 3000, 1, BASE + 2100);
            assertEquals(0.0, fine.getFirst().metrics().get(QUEUE_WAITING).last());
            assertFalse(fine.getFirst().metrics().get(QUEUE_WAITING).partial());
            assertTrue(fine.get(2).metrics().isEmpty());
            assertTrue(store.ingestInfrastructure(List.of(), BASE + 5500));
            assertTrue(store.query(queue.id(), BASE, BASE + 2000, 1, BASE + 5500).stream().allMatch(point -> point.metrics().isEmpty()));
        }
        try (var reopened = new ResourceHistoryStore(policy(directory, 4), "infra")) {
            assertTrue(reopened.ingestInfrastructure(List.of(batch), BASE + 5500));
            assertEquals(queue, reopened.archived().getFirst().resource());
            var coarse = reopened.query(queue.id(), BASE, BASE + 4000, 4, BASE + 5500).getFirst().metrics().get(QUEUE_WAITING);
            assertEquals(3, coarse.count());
            assertEquals(13.0 / 3, coarse.average(), 0.001);
            assertEquals(9.0, coarse.peak());
            assertEquals(4.0, coarse.last());
            assertEquals(BASE + 1600, coarse.measuredAt());
            assertTrue(coarse.partial());
        }
    }

    @Test
    void keepsPrimaryAndReplicaSeparateAndPreservesCommittedSeriesOnBudgetRejection(@TempDir Path directory) throws Exception {
        var primary = new InfrastructureResource("cache-1", "node-1", "orders", "orders", Kind.CACHE, CacheMode.REPLICATED, Placement.PRIMARY);
        var replica = new InfrastructureResource("cache-2", "node-2", "inventory", "orders", Kind.CACHE, CacheMode.REPLICATED, Placement.REPLICA);
        var primaryReading = new GaugeReading(1, BASE + 10, Map.of(CACHE_ENTRIES, 12.0), false);
        var replicaReading = new GaugeReading(1, BASE + 10, Map.of(CACHE_ENTRIES, 10.0), false);
        var primaries = new InfrastructureInput(primary, 1000, List.of(primaryReading));
        var replicas = new InfrastructureInput(replica, 1000, List.of(replicaReading));
        try (var store = new ResourceHistoryStore(policy(directory, 1), "infra")) {
            assertTrue(store.ingestInfrastructure(List.of(primaries), BASE + 2300));
            assertFalse(store.ingestInfrastructure(List.of(replicas), BASE + 2300));
            assertEquals(12.0, store.query(primary.id(), BASE, BASE + 1000, 1, BASE + 2300).getFirst().metrics().get(CACHE_ENTRIES).last());
            assertTrue(store.query(replica.id(), BASE, BASE + 1000, 1, BASE + 2300).getFirst().metrics().isEmpty());
        }
        try (var reopened = new ResourceHistoryStore(policy(directory, 2), "infra")) {
            assertTrue(reopened.ingestInfrastructure(List.of(primaries, replicas), BASE + 2300));
            assertEquals(10.0, reopened.query(replica.id(), BASE, BASE + 1000, 1, BASE + 2300).getFirst().metrics().get(CACHE_ENTRIES).last());
            assertEquals(2, reopened.usage().series());
        }
    }

    private static ResourceHistoryConfig policy(Path directory, int maxSeries) {
        return new ResourceHistoryConfig(true, directory.toString(), 1000, 8, 65536, maxSeries, 30,
                List.of(new ResourceHistoryConfig.Tier(1, 2), new ResourceHistoryConfig.Tier(4, 240)));
    }
}
