package com.approok.core.traffic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.PerformanceTrendCounters.Settings;
import com.approok.core.traffic.TrafficTrendCounters.Range;

class ResourcePerformanceCountersTest {
	@Test void isolatesListenersAndTracksIdleAndAbortedSeparately() {
		var time = new AtomicLong(10_250);
		var counters = new PerformanceTrendCounters(policy(2), new Settings(true, true), time::get);
		var resources = counters.resources();
		var first = resources.registerHttp("first", "stable");
		var second = resources.registerHttp("second", null);
		first.record(true, 20_000_000L);
		first.abort();
		second.record(false, 2_000_000L);
		time.set(11_250);
		first.close();
		first.close();
		time.set(13_000);

		var report = resources.report("node", new Range(10_000, 13_000));
		var active = report.resources().get(1);
		var closed = report.resources().getFirst();
		assertTrue(active.active());
		assertFalse(closed.active());
		assertEquals("stable", closed.historyKey());
		var failed = closed.buckets().getFirst();
		assertTrue(failed.partial());
		assertEquals(750, failed.coveredMs());
		assertEquals(1, failed.observations());
		assertEquals(1, failed.errors());
		assertEquals(1, failed.aborted());
		assertEquals(1, failed.histogram()[PerformanceTrendCounters.bin(20_000_000)]);
		assertEquals(250, closed.buckets().getLast().coveredMs());
		assertEquals(2, closed.buckets().size());
		var quiet = active.buckets().getLast();
		assertFalse(quiet.partial());
		assertEquals(1_000, quiet.coveredMs());
		assertEquals(0, quiet.observations());
		assertNull(quiet.lastObservedAt());
		assertEquals(0, quiet.histogram().length);
		assertTrue(counters.report("node", new Range(10_000, 13_000)).history().buckets().stream()
				.flatMap(bucket -> bucket.counts().stream()).noneMatch(count -> count.series().component() == PerformanceTrendCounters.OBSERVATIONS));
	}

	@Test void retainsNewResourceObservationsAfterAReportEvictsTheActiveBucket() {
		var time = new AtomicLong(10_000);
		var resources = new PerformanceTrendCounters(policy(1), new Settings(true, true), time::get).resources();
		var listener = resources.registerHttp("listener", null);
		listener.record(true, 2_000_000);
		time.set(15_000);
		var firstReport = resources.report("node", new Range(12_000, 15_000));
		assertTrue(firstReport.resources().getFirst().buckets().stream().allMatch(bucket -> bucket.observations() == 0));

		time.set(10_250);
		listener.abort();
		listener.record(false, 1_000_000);
		time.set(11_000);
		var bucket = resources.report("node", new Range(10_000, 11_000)).resources().getFirst().buckets().getFirst();
		assertEquals(2, bucket.revision());
		assertEquals(1, bucket.observations());
		assertEquals(0, bucket.errors());
		assertEquals(1, bucket.aborted());
		assertEquals(1, bucket.histogram()[0]);
		assertEquals(10_250L, bucket.lastObservedAt());
	}

	@Test void retainsClosedResourcesUntilTheirFineBucketsExpireAndEnforcesReportBound() {
		var time = new AtomicLong(10_000);
		var counters = new PerformanceTrendCounters(policy(1), new Settings(true, true), time::get);
		var resources = counters.resources();
		var first = resources.registerConsumer("orders");
		var duplicate = resources.registerConsumer("orders");
		first.close();
		assertNull(resources.registerConsumer("inventory"));
		time.set(12_000);
		duplicate.record(false, 1_000_000);
		duplicate.close();
		time.set(13_000);
		assertNull(resources.registerConsumer("inventory"));
		var retained = resources.report("node", new Range(11_000, 13_000));
		assertTrue(retained.truncated());
		assertEquals(1, retained.resources().getFirst().buckets().getLast().observations());
		time.set(16_000);
		assertNotNull(resources.registerConsumer("inventory"));
		assertEquals(Protocol.EVENTBUS, resources.report("node", new Range(14_000, 16_000)).resources().getFirst().protocol());
		assertThrows(IllegalArgumentException.class, () -> resources.report("node", new Range(0, 33_000)));
	}

	private static PerformanceHistoryConfig policy(int resources) {
		var tiers = List.of(new TrendConfig.Tier(1, 60, 1 << 19), new TrendConfig.Tier(5, 120, 1 << 19),
				new TrendConfig.Tier(10, 240, 1 << 19));
		var storage = new TrendConfig(true, "unused", 1 << 20, 2, 250, 30, tiers);
		return new PerformanceHistoryConfig(true, true, 4, 16, storage,
				new PerformanceHistoryConfig.Resources(true, true, resources, 32, 1 << 20));
	}
}
