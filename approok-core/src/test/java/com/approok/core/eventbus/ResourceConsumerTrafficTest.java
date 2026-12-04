package com.approok.core.eventbus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.traffic.ResourcePerformanceCounters.Sample;
import com.approok.core.traffic.TrafficTrendCounters.Range;

class ResourceConsumerTrafficTest {
	@Test void recordsOneHandlerOrTerminalResultWithoutChangingLegacyReplyCounts() throws InterruptedException {
		var tiers = List.of(new TrendConfig.Tier(1, 10, 1 << 19), new TrendConfig.Tier(5, 20, 1 << 19),
				new TrendConfig.Tier(10, 30, 1 << 19));
		var storage = new TrendConfig(true, "unused", 1 << 20, 2, 250, 30, tiers);
		var policy = new PerformanceHistoryConfig(false, true, 5, 16, storage,
				new PerformanceHistoryConfig.Resources(false, true, 2, 32, 1 << 20));
		var performance = new PerformanceTrendCounters(policy, new PerformanceTrendCounters.Settings(false, true));
		var stopwatch = new AtomicLong(0);
		long from = System.currentTimeMillis() / 1000 * 1000;
		var registration = performance.resources().registerConsumer("fixture");
		var traffic = new ConsumerTraffic(stopwatch::get, performance, registration);

		var publication = traffic.begin(true);
		stopwatch.addAndGet(2_000_000);
		publication.finish(false, false);
		var request = traffic.begin(false);
		request.finish(false, false);
		request.observeReply(true, false);
		stopwatch.addAndGet(8_000_000);
		request.observeReply(false, true);
		var thrown = traffic.begin(false);
		stopwatch.addAndGet(5_000_000);
		thrown.fail();
		thrown.finish(true, true);
		thrown.observeReply(true, true);
		traffic.begin(false).finish(false, false);

		long closed = (System.currentTimeMillis() / 1000 + 1) * 1000;
		Thread.sleep(Math.max(0, closed - System.currentTimeMillis()));
		var range = new Range(from, closed);
		var buckets = performance.resources().report("node", range).resources().getFirst().buckets();
		assertEquals(3, buckets.stream().mapToLong(Sample::observations).sum());
		assertEquals(2, buckets.stream().mapToLong(Sample::errors).sum());
		var legacy = performance.report("node", range).history().buckets().stream()
				.flatMap(bucket -> bucket.counts().stream()).toList();
		assertEquals(2, legacy.stream().filter(count -> count.series().component() == PerformanceTrendCounters.OBSERVATIONS)
				.mapToLong(count -> count.total()).sum());
		assertEquals(1, legacy.stream().filter(count -> count.series().component() == PerformanceTrendCounters.ERRORS)
				.mapToLong(count -> count.total()).sum());
	}
}
