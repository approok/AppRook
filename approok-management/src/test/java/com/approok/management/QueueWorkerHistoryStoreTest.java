package com.approok.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.cache.InfrastructureHistorySampler.Kind;
import com.approok.cache.InfrastructureHistorySampler.Placement;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.type.CacheMode;
import com.approok.management.ResourceHistoryStore.GaugeReading;
import com.approok.management.ResourceHistoryStore.InfrastructureInput;
import com.approok.management.ResourceHistoryStore.InfrastructureResource;
import com.approok.management.ResourceHistoryStore.Metric;
import com.approok.management.ResourceHistoryStore.WorkerCounters;

class QueueWorkerHistoryStoreTest {
	private static final long BASE = 1_800_000_000_000L;

	@Test
	void combinesExecutionHistogramsAndKeepsIdleDistinctFromMissingAcrossRestart(@TempDir Path directory) throws Exception {
		var config = new ResourceHistoryConfig(true, directory.toString(), 1000, 8, 65536, 12, 30,
				List.of(new ResourceHistoryConfig.Tier(1, 30), new ResourceHistoryConfig.Tier(4, 300)));
		var worker = new InfrastructureResource("worker", "node-a", "eventbus", "jobs", Kind.QUEUE, CacheMode.LOCAL, Placement.WORKER, "instance-1");
		var older = new InfrastructureResource("previous", "node-a", "eventbus", "jobs", Kind.QUEUE, CacheMode.LOCAL, Placement.WORKER, "instance-0");
		var readings = new InfrastructureInput(worker, 1000, List.of(
				reading(1, BASE + 100, 18, 1, 2, 3),
				reading(2, BASE + 1100, 0, 1, PerformanceTrendCounters.BIN_COUNT - 1, 4),
				reading(3, BASE + 2100, 0, 0, 0, null)));
		try (var store = new ResourceHistoryStore(config, "queue-workers")) {
			assertTrue(store.ingestInfrastructure(List.of(readings, new InfrastructureInput(older, 1000,
					List.of(reading(1, BASE + 200, 1, 0, 0, 0)))), BASE + 4000));
			var buckets = store.query(worker.id(), BASE, BASE + 4000, 1, BASE + 4000);
			assertTrue(buckets.get(1).worker().executionP95Overflow());
			assertEquals(0, buckets.get(2).worker().completed());
			assertEquals(0, buckets.get(2).worker().failed());
			assertNull(buckets.get(2).worker().executionP95Ms());
			assertTrue(buckets.get(2).metrics().isEmpty());
			assertNull(buckets.get(3).worker());
		}
		try (var reopened = new ResourceHistoryStore(config, "queue-workers")) {
			assertTrue(reopened.ingestInfrastructure(List.of(readings), BASE + 5000));
			var combined = reopened.query(worker.id(), BASE, BASE + 4000, 4, BASE + 5000).getFirst();
			assertEquals(18, combined.worker().completed());
			assertEquals(2, combined.worker().failed());
			assertEquals(20, combined.worker().executionLatencySamples());
			assertEquals(4, combined.worker().executionP95Ms());
			assertEquals(4.0, combined.metrics().get(Metric.QUEUE_WORKER_WAITING).peak());
			assertEquals(3.0, combined.worker().observedSeconds());
			assertTrue(combined.worker().partial());
			assertEquals(2, reopened.archived().size());
		}
	}

	private static GaugeReading reading(long sequence, long measuredAt, long completed, long failed, int bin, Integer waiting) {
		long[] latency = new long[PerformanceTrendCounters.BIN_COUNT];
		latency[bin] = completed + failed;
		Map<Metric, Double> load = waiting == null ? Map.of()
				: Map.of(Metric.QUEUE_WORKER_WAITING, waiting.doubleValue(), Metric.QUEUE_WORKER_RUNNING, 1.0);
		return new GaugeReading(sequence, measuredAt, load, false, 0,
				new WorkerCounters(completed, failed, latency, 1_000_000_000, measuredAt, false));
	}
}
