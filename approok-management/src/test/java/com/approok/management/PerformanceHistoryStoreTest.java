package com.approok.management;

import static com.approok.core.traffic.PerformanceTrendCounters.COVERAGE;
import static com.approok.core.traffic.PerformanceTrendCounters.ERRORS;
import static com.approok.core.traffic.PerformanceTrendCounters.OBSERVATIONS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.TrafficTrendCounters.Bucket;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Report;
import com.approok.core.traffic.TrafficTrendCounters.Series;

class PerformanceHistoryStoreTest {
	private static final long BASE = 120_000;

	@Test void rollsUpBinsAcrossTimeAndSourcesWithoutAveragingPercentiles(@TempDir Path directory) throws Exception {
		var policy = new TrendConfig(true, directory.toString(), 1024 * 1024, 2, 250, 100, List.of(
				new TrendConfig.Tier(1, 2, 65536), new TrendConfig.Tier(3, 20, 65536), new TrendConfig.Tier(12, 60, 65536)));
		var a = report("a", BASE, 96, 1, 0, 96);
		var b = report("b", BASE + 1000, 4, 3, 16, 4);
		var noTiming = report("b", BASE + 2000, 1, 0, 0, 0);
		try (var store = new TrafficTrendStore(policy, "performance", 2)) {
			store.ingest(List.of(a, b, noTiming, a), BASE + 3000);
			var middle = query(store, BASE, BASE + 3000, 3, BASE + 4000);
			assertEquals(101, middle.observations());
			assertEquals(4, middle.errors());
			assertEquals(400.0 / 101, middle.errorRatePercent(), 0.0001);
			assertEquals(100, middle.latencySamples());
			assertEquals(1, middle.p95Ms().intValue());
			assertEquals(BASE + 2100, middle.lastObservedAt().longValue());
			assertEquals(4L, middle.latencyHistogram().get(16));
			var third = store.query(BASE + 2000, BASE + 3000, 1, "b", Metric.HTTP_PERFORMANCE, BASE + 3100);
			var only = PerformanceHistoryService.summarize(third.buckets().getFirst(), 1, List.of());
			assertEquals(0, only.errorRatePercent().intValue());
			assertNull(only.p95Ms());
			assertTrue(store.ingest(List.of(report("c", BASE + 2000, 1, 0, 0, 1)), BASE + 3200), "A third logical series is rejected");
			store.maintain(BASE + 16_000);
			assertEquals("missing", query(store, BASE, BASE + 1000, 1, BASE + 16_000).coverage());
		}
		try (var reopened = new TrafficTrendStore(policy, "performance", 2)) {
			reopened.ingest(List.of(a, b), BASE + 20_000);
			var rolled = query(reopened, BASE, BASE + 12000, 12, BASE + 20_000);
			assertEquals(101, rolled.observations());
			assertEquals(1, rolled.p95Ms().intValue());
			assertEquals(2, reopened.seriesCount());
		}
	}

	private static PerformanceHistoryService.Point query(TrafficTrendStore store, long from, long to, int width, long now) throws Exception {
		var query = store.query(from, to, width, null, Metric.HTTP_PERFORMANCE, now);
		return PerformanceHistoryService.summarize(query.buckets().getFirst(), 2, query.impacts());
	}

	private static Report report(String node, long start, long total, long errors, int bin, long sampleCount) {
		var counts = new java.util.ArrayList<Count>();
		counts.add(new Count(series(COVERAGE), 1000));
		counts.add(new Count(series(OBSERVATIONS), total, start + 100));
		if (errors != 0) counts.add(new Count(series(ERRORS), errors));
		if (sampleCount != 0) counts.add(new Count(series(bin), sampleCount));
		return new Report(node, 1, List.of(new Bucket(start, total, 1000, false, counts)));
	}

	private static Series series(int component) { return new Series(Metric.HTTP_PERFORMANCE, null, null, null, component); }
}
