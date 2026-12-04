package com.approok.management;

import static com.approok.management.ResourceHistoryStore.Metric.CACHE_ENTRIES;
import static com.approok.management.ResourceHistoryStore.Metric.CACHE_READS_PER_SECOND;
import static com.approok.management.ResourceHistoryStore.Metric.CACHE_WRITES_PER_SECOND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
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

class CacheRateHistoryStoreTest {
	private static final long BASE = 1_800_000_000_000L;

	@Test
	void completeRateCoverageUsesMeasuredTimeWhileGaugesStillUseSampleCount(@TempDir Path directory) throws Exception {
		var config = new ResourceHistoryConfig(true, directory.toString(), 1000, 32, 65536, 6, 30,
				List.of(new ResourceHistoryConfig.Tier(60, 600)));
		var caller = new InfrastructureResource("caller", "node-a", "orders", "items", Kind.CACHE, CacheMode.REPLICATED, Placement.CALLER);
		var primary = new InfrastructureResource("primary", "node-a", "orders", "items", Kind.CACHE, CacheMode.REPLICATED, Placement.PRIMARY);
		var rates = new ArrayList<GaugeReading>();
		var gauges = new ArrayList<GaugeReading>();
		for (int sequence = 1; sequence <= 10; sequence++) {
			long time = BASE + 6000L * sequence - 1;
			rates.add(new GaugeReading(sequence, time, Map.of(CACHE_READS_PER_SECOND, 1.0), false, 6_000_000_000L));
			gauges.add(new GaugeReading(sequence, time, Map.of(CACHE_ENTRIES, 1.0), false));
		}
		rates.add(new GaugeReading(11, BASE + 60_001, Map.of(CACHE_READS_PER_SECOND, 1.0), false, 6_000_000_000L));
		rates.add(new GaugeReading(12, BASE + 120_001, Map.of(CACHE_READS_PER_SECOND, 1.0), false, 6_000_000_000L));
		long now = BASE + 121_000;
		try (var store = new ResourceHistoryStore(config, "cache-rates")) {
			assertTrue(store.ingestInfrastructure(List.of(new InfrastructureInput(caller, 5000, rates),
					new InfrastructureInput(primary, 5000, gauges)), now));
			var buckets = store.query(caller.id(), BASE, BASE + 180_000, 60, now);
			var complete = buckets.getFirst().metrics().get(CACHE_READS_PER_SECOND);
			assertEquals(10, complete.count());
			assertEquals(60.0, complete.observedSeconds());
			assertFalse(complete.partial());
			var shortBucket = buckets.get(1).metrics().get(CACHE_READS_PER_SECOND);
			assertEquals(BASE + 60_001, shortBucket.measuredAt());
			assertEquals(6.0, shortBucket.observedSeconds());
			assertTrue(shortBucket.partial());
			assertTrue(buckets.getLast().metrics().get(CACHE_READS_PER_SECOND).partial());
			assertTrue(store.query(primary.id(), BASE, BASE + 60_000, 60, now).getFirst().metrics().get(CACHE_ENTRIES).partial());
		}
	}

	@Test
	void weightsByDurationAndKeepsCallerAndPrimarySeriesSeparateAcrossReplay(@TempDir Path directory) throws Exception {
		var config = new ResourceHistoryConfig(true, directory.toString(), 1000, 8, 65536, 6, 30,
				List.of(new ResourceHistoryConfig.Tier(1, 2), new ResourceHistoryConfig.Tier(4, 240)));
		var caller = new InfrastructureResource("caller", "node-a", "orders", "items", Kind.CACHE, CacheMode.REPLICATED, Placement.CALLER);
		var primary = new InfrastructureResource("primary", "node-a", "orders", "items", Kind.CACHE, CacheMode.REPLICATED, Placement.PRIMARY);
		var rates = new InfrastructureInput(caller, 1000, List.of(
				new GaugeReading(1, BASE + 1100, Map.of(CACHE_READS_PER_SECOND, 6.0, CACHE_WRITES_PER_SECOND, 0.0), false, 1_000_000_000),
				new GaugeReading(2, BASE + 3100, Map.of(CACHE_READS_PER_SECOND, 1.0, CACHE_WRITES_PER_SECOND, 2.0), false, 2_000_000_000)));
		var gauges = new InfrastructureInput(primary, 1000, List.of(
				new GaugeReading(1, BASE + 1100, Map.of(CACHE_ENTRIES, 21.0), false)));
		try (var store = new ResourceHistoryStore(config, "cache-rates")) {
			assertTrue(store.ingestInfrastructure(List.of(rates, gauges), BASE + 3500));
			var fine = store.query(caller.id(), BASE, BASE + 2000, 1, BASE + 3500);
			assertTrue(fine.getFirst().metrics().isEmpty());
			assertEquals(0.0, fine.getLast().metrics().get(CACHE_WRITES_PER_SECOND).last());
		}
		try (var reopened = new ResourceHistoryStore(config, "cache-rates")) {
			assertTrue(reopened.ingestInfrastructure(List.of(rates, gauges), BASE + 5000));
			var activity = reopened.query(caller.id(), BASE, BASE + 4000, 4, BASE + 5000).getFirst().metrics();
			var reads = activity.get(CACHE_READS_PER_SECOND);
			assertEquals(2, reads.count());
			assertEquals(8.0 / 3, reads.average(), 0.000001);
			assertEquals(6.0, reads.peak());
			assertEquals(1.0, reads.last());
			assertEquals(3.0, reads.observedSeconds());
			assertTrue(reads.partial());
			assertEquals(4.0 / 3, activity.get(CACHE_WRITES_PER_SECOND).average(), 0.000001);
			var entries = reopened.query(primary.id(), BASE, BASE + 4000, 4, BASE + 5000).getFirst().metrics();
			assertEquals(21.0, entries.get(CACHE_ENTRIES).average());
			assertNull(entries.get(CACHE_ENTRIES).observedSeconds());
			assertEquals(1, entries.size());
		}
	}
}
