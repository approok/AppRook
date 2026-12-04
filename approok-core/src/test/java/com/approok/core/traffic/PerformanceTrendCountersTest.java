package com.approok.core.traffic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Range;

class PerformanceTrendCountersTest {
	@Test void preservesLastObservationAndSeparatesTheLatencyAndErrorDenominators() {
		var clock = new AtomicLong(8000);
		var storage = new TrendConfig(true, "unused", 65536, 3, 250, 20,
				List.of(new TrendConfig.Tier(1, 5, 65536), new TrendConfig.Tier(3, 10, 65536), new TrendConfig.Tier(12, 12, 65536)));
		var policy = new PerformanceHistoryConfig(true, false, 3, 8, storage);
		var counters = new PerformanceTrendCounters(policy, new PerformanceTrendCounters.Settings(true, false), clock::get);
		counters.record(Protocol.HTTP, false, 1_000_000);
		clock.set(8140);
		counters.record(Protocol.HTTP, true, -1);
		counters.record(Protocol.EVENTBUS, true, 100);
		clock.set(8500);
		counters.record(Protocol.HTTP, false, 70_000_000_000L);
		clock.set(10_000);
		var report = counters.report("node", new Range(7000, 10_000));
		assertEquals(2, report.history().buckets().size());
		Map<Integer, Count> counts = report.history().buckets().getFirst().counts().stream()
				.collect(Collectors.toMap(count -> count.series().component(), count -> count));
		assertEquals(3, counts.get(PerformanceTrendCounters.OBSERVATIONS).total());
		assertEquals(8500L, counts.get(PerformanceTrendCounters.OBSERVATIONS).lastObservedAt().longValue());
		assertEquals(1, counts.get(PerformanceTrendCounters.ERRORS).total());
		assertEquals(1, counts.get(0).total());
		assertEquals(1, counts.get(PerformanceTrendCounters.BIN_COUNT - 1).total());
		assertEquals(1, report.history().buckets().getLast().counts().size(), "A covered, empty interval");
		clock.set(12_000);
		assertTrue(counters.report("node", new Range(7000, 10_000)).history().buckets().isEmpty(), "Pending window is bounded");
	}
}
