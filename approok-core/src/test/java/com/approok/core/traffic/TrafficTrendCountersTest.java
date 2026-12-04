package com.approok.core.traffic;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Range;
import com.approok.core.traffic.TrafficTrendCounters.Series;

class TrafficTrendCountersTest {
	@Test void reportsNonOverlappingClosedBucketsWithZerosAndStableReplays() {
		var clock = new AtomicLong(1250);
		var config = new TrendConfig(true, "trend-fixture", 1024 * 1024, 5, 250, 20,
				List.of(new TrendConfig.Tier(1, 5, 10_000), new TrendConfig.Tier(2, 10, 10_000),
						new TrendConfig.Tier(4, 20, 10_000)));
		var counters = new TrafficTrendCounters(config, clock::get);
		var edge = new Series(Metric.HTTP, "one", "two", null);
		counters.record(edge, 2);
		counters.record(edge, 3);
		clock.set(3000);
		counters.record(edge, 7);
		var range = new Range(0, 4000);
		var first = counters.report("one", range);
		assertEquals(2, first.buckets().size());
		assertEquals(750, first.buckets().getFirst().coveredMs());
		assertTrue(first.buckets().getFirst().partial());
		assertEquals(5, first.buckets().getFirst().counts().getFirst().total());
		assertFalse(first.buckets().getLast().partial());
		assertEquals(1000, first.buckets().getLast().coveredMs());
		assertTrue(first.buckets().getLast().counts().isEmpty());
		assertEquals(first, counters.report("one", range));
		clock.set(4000);
		assertEquals(7, counters.report("one", range).buckets().getLast().counts().getFirst().total());
	}

	@Test void defaultProfileIsOptInAndValidatesDivisibility() {
		var settings = TelemetryConfig.of(new JsonObject("{\"schemaVersion\":1,\"trends\":{\"directory\":null}}"));
		var config = settings.trends();
		assertFalse(config.enabled());
		assertEquals(settings, Json.decodeValue(Json.encode(settings), TelemetryConfig.class));
		assertEquals(List.of(60, 900, 3600), config.tiers().stream().map(TrendConfig.Tier::resolutionSeconds).toList());
		assertEquals(List.of(172_800L, 2_592_000L, 15_552_000L), config.tiers().stream().map(TrendConfig.Tier::retentionSeconds).toList());
		assertThrows(IllegalArgumentException.class, () -> new TrendConfig(false, null, 100_000, 5, 250, 20,
				List.of(new TrendConfig.Tier(2, 5, 1000), new TrendConfig.Tier(3, 10, 1000), new TrendConfig.Tier(6, 20, 1000))));
	}
}
