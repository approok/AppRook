package com.approok.management;

import static com.approok.management.ResourceHistoryStore.Metric.JVM_CPU;
import static com.approok.management.ResourceHistoryStore.Metric.HEAP_USED;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.cluster.NodeResourceBuffer;
import com.approok.core.cluster.NodeResourceBuffer.Reading;
import com.approok.core.cluster.NodeResourceSample;
import com.approok.core.cluster.NodeGcHistory;
import com.approok.core.telemetry.ResourceHistoryConfig;

class ResourceHistoryStoreTest {
    private static final long BASE = 1_800_000_000_000L;
    private static final NodeResourceBuffer.Settings SETTINGS = new NodeResourceBuffer.Settings(true, true, false, 1000);

    @Test
    void weightsBySamplesAndKeepsCoarseLayerAcrossCompactionAndReplay(@TempDir Path directory) throws Exception {
        var config = policy(directory, 32);
        var report = input("orders-v1", sample(1, 10, 0, 1024L), sample(2, 200, 20, 2048L), sample(3, 1100, 100, null));
        try (var store = new ResourceHistoryStore(config, "test")) {
            assertTrue(store.ingest(List.of(report), BASE + 2000));
            assertTrue(store.ingest(List.of(report), BASE + 2000));
            var zero = store.query("orders-v1", BASE, BASE + 1000, 1, BASE + 2000).getFirst().metrics().get(JVM_CPU);
            assertEquals(2, zero.count());
            assertEquals(10, zero.average(), 0.01);
            var coarse = store.query("orders-v1", BASE, BASE + 4000, 4, BASE + 2300).getFirst().metrics();
            var cpu = coarse.get(JVM_CPU);
            assertEquals(3, cpu.count());
            assertEquals(40, cpu.average(), 0.01);
            assertEquals(100, cpu.peak(), 0.01);
            assertEquals(100, cpu.last(), 0.01);
            assertEquals(BASE + 1100, cpu.measuredAt());
            assertTrue(cpu.partial());
            assertEquals(1536, coarse.get(HEAP_USED).average(), 0.01);
            assertTrue(store.ingest(List.of(), BASE + 5000));
            assertTrue(store.query("orders-v1", BASE, BASE + 2000, 1, BASE + 5000).stream().allMatch(point -> point.metrics().isEmpty()));
        }
        try (var reopened = new ResourceHistoryStore(config, "test")) {
            assertTrue(reopened.ingest(List.of(report, input("orders-v2", sample(1, 5010, 0, null))), BASE + 5500));
            assertEquals(3, reopened.query("orders-v1", BASE, BASE + 4000, 4, BASE + 5500).getFirst().metrics().get(JVM_CPU).count());
            assertEquals(0, reopened.query("orders-v2", BASE + 4000, BASE + 8000, 4, BASE + 5500).getFirst().metrics().get(JVM_CPU).last(), 0.01);
            assertTrue(reopened.query("orders-v1", BASE + 4000, BASE + 8000, 4, BASE + 5500).getFirst().metrics().isEmpty());
            assertEquals(2, reopened.archived().size());
        }
    }

    @Test
    void gcKeepsOldGaugeFilesAndReplaysCoverageAndLatePausesOnce(@TempDir Path directory) throws Exception {
        var base = policy(directory, 32);
        var config = new ResourceHistoryConfig(true, base.directory(), base.pollIntervalMs(), base.maxPendingSamples(),
                base.maxDiskBytes(), base.maxSeries(), base.maxQueryBuckets(), base.tiers(),
                new ResourceHistoryConfig.Gc(true, 60, 8 * 1024 * 1024));
        Files.writeString(directory.resolve("store.json"), """
                {"version":1,"cluster":"test","resolutions":[1,4]}
                """);
        Files.writeString(directory.resolve(BASE + ".resources.json"), """
                {"startMs":%d,"sources":[{"nodeId":"orders-v1","name":"orders","intervalMs":1000,"sequence":1,"rows":[
                  {"resolutionSeconds":4,"startMs":%d,"gauges":{"JVM_CPU":{"count":1,"sum":25.5,"peak":25.5,"last":25.5,"measuredAt":%d}}}
                ]}]}
                """.formatted(BASE, BASE, BASE + 30));
        var a = gc(new NodeGcHistory.Slice(1, BASE, 1, 1, 500_000, 500_000),
                new NodeGcHistory.Slice(2, BASE + 1000, 1, 0, 0, 0));
        var late = gc(new NodeGcHistory.Slice(3, BASE, 0, 2, 2_000_000, 1_500_000));
        try (var store = new ResourceHistoryStore(config, "test")) {
            assertNull(store.query("orders-v1", BASE, BASE + 4000, 4, BASE + 2100).getFirst().gc());
            assertTrue(store.ingest(List.of(a), BASE + 2200));
            assertTrue(store.ingest(List.of(late), BASE + 2200));
            var points = store.query("orders-v1", BASE, BASE + 3000, 1, BASE + 2200);
            assertEquals(3, points.getFirst().gc().count().longValue());
            assertEquals(0, points.get(1).gc().count().longValue());
            assertNull(points.get(2).gc());
            assertTrue(store.ingest(List.of(), BASE + 5000));
        }
        try (var reopened = new ResourceHistoryStore(config, "test")) {
            assertTrue(reopened.ingest(List.of(a, late), BASE + 5100));
            var row = reopened.query("orders-v1", BASE, BASE + 4000, 4, BASE + 5100).getFirst();
            assertEquals(25.5, row.metrics().get(JVM_CPU).average(), 0.001);
            assertEquals(new ResourceHistoryStore.GcPoint(3L, 2.5, 1.5, 2, 4, false), row.gc());
            assertEquals(4, reopened.usage().series());
        }
    }

    @Test
    void evictedLatePauseInvalidatesPreviouslyObservedZeroAcrossPartitions(@TempDir Path directory) throws Exception {
        var base = policy(directory, 32);
        var config = new ResourceHistoryConfig(true, base.directory(), base.pollIntervalMs(), base.maxPendingSamples(),
                base.maxDiskBytes(), base.maxSeries(), base.maxQueryBuckets(), base.tiers(),
                new ResourceHistoryConfig.Gc(true, 60, 8 * 1024 * 1024));
        try (var store = new ResourceHistoryStore(config, "test")) {
            var covered = gc(new NodeGcHistory.Slice(1, BASE, 1, 0, 0, 0), new NodeGcHistory.Slice(2, BASE + 1000, 1, 0, 0, 0),
                    new NodeGcHistory.Slice(3, BASE + 2000, 1, 0, 0, 0), new NodeGcHistory.Slice(4, BASE + 3000, 1, 0, 0, 0));
            assertTrue(store.ingest(List.of(covered), BASE + 4800));
            assertEquals(0, store.query("orders-v1", BASE, BASE + 4000, 4, BASE + 4800).getFirst().gc().count().longValue());
            var loss = new NodeGcHistory.Loss(BASE + 1000, BASE + 2000);
            var report = new NodeGcHistory.Report(NodeGcHistory.State.OBSERVING, 6, 6,
                    List.of(new NodeGcHistory.Slice(6, BASE + 4000, 1, 0, 0, 0)), loss);
            var next = new ResourceHistoryStore.Input("orders", new NodeResourceBuffer.Report("orders-v1", SETTINGS, 0, 0, List.of(), report));
            assertTrue(store.ingest(List.of(next), BASE + 5900));
        }
        try (var reopened = new ResourceHistoryStore(config, "test")) {
            var gc = reopened.query("orders-v1", BASE, BASE + 4000, 4, BASE + 6400).getFirst().gc();
            assertEquals(4, gc.observedSeconds());
            assertTrue(gc.lateDataLost());
            assertNull(gc.count());
        }
    }

    @Test
    void seriesRejectionPreservesCommittedData(@TempDir Path directory) throws Exception {
        try (var store = new ResourceHistoryStore(policy(directory, 1), "test")) {
            assertTrue(store.ingest(List.of(input("orders-v1", sample(1, 10, 25, null))), BASE + 2000));
            assertFalse(store.ingest(List.of(input("orders-v2", sample(1, 200, 75, null))), BASE + 2500));
            assertEquals(25, store.query("orders-v1", BASE, BASE + 1000, 1, BASE + 2500).getFirst().metrics().get(JVM_CPU).last(), 0.01);
            assertTrue(store.query("orders-v2", BASE, BASE + 1000, 1, BASE + 2500).getFirst().metrics().isEmpty());
            assertEquals(1, store.usage().series());
        }
    }

    private static ResourceHistoryStore.Input gc(NodeGcHistory.Slice... slices) {
        var report = new NodeGcHistory.Report(NodeGcHistory.State.OBSERVING, slices[0].sequence(), slices[slices.length - 1].sequence(), List.of(slices));
        return new ResourceHistoryStore.Input("orders", new NodeResourceBuffer.Report("orders-v1", SETTINGS, 0, 0, List.of(), report));
    }

    private static ResourceHistoryConfig policy(Path dir, int series) {
        return new ResourceHistoryConfig(true, dir.toString(), 1000, 8, 65536, series, 30,
                List.of(new ResourceHistoryConfig.Tier(1, 2), new ResourceHistoryConfig.Tier(4, 240)));
    }

    private static ResourceHistoryStore.Input input(String id, Reading... readings) {
        return new ResourceHistoryStore.Input("orders",
                new NodeResourceBuffer.Report(id, SETTINGS, readings[0].sequence(), readings[readings.length - 1].sequence(), List.of(readings)));
    }

    private static Reading sample(long sequence, long offset, double cpu, Long heap) {
        return new Reading(sequence, new NodeResourceSample(BASE + offset, new NodeResourceSample.Jvm(cpu, heap, null, null), null));
    }
}
