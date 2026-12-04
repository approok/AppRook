package com.approok.management;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32C;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.TrafficTrendCounters.Bucket;
import com.approok.core.traffic.TrafficTrendCounters.Count;
import com.approok.core.traffic.TrafficTrendCounters.Metric;
import com.approok.core.traffic.TrafficTrendCounters.Report;
import com.approok.core.traffic.TrafficTrendCounters.Series;

class TrafficTrendStoreTest {
	private static final long HOUR = 3_600_000L;
	private static final long BASE = HOUR * 20;
	private static final Series EDGE = new Series(Metric.HTTP, "gateway", "orders", null);

	@Test void rollupsReplaceRevisionsAndSurviveRetentionAndRestart(@TempDir Path directory) throws Exception {
		var policy = config(directory, TrendConfig.DEFAULT_TIERS);
		long now = BASE + HOUR + 1;
		try (var store = new TrafficTrendStore(policy, "cluster")) {
			for (int i = 0; i < 60; i++) {
				long start = BASE + i * 60_000L;
				store.ingest(List.of(report(start, 1, i + 1)), start + 60_000);
			}
			assertEquals(1, total(store.query(BASE, BASE + 60_000, 60, null, now)));
			var quarters = store.query(BASE, BASE + HOUR, 900, null, now).buckets();
			assertEquals(List.of(120L, 345L, 570L, 795L), quarters.stream()
					.map(bucket -> bucket.sources().getFirst().counts().getFirst().total()).toList());
			assertEquals(1830, total(store.query(BASE, BASE + HOUR, 3600, null, now)));
			assertEquals(HOUR, store.query(BASE, BASE + HOUR, 3600, null, now)
					.buckets().getFirst().sources().getFirst().coveredMs());

			long revised = BASE + 55 * 60_000L;
			store.ingest(List.of(report(revised, 1, 56), report(revised, 2, 156)), now);
			store.ingest(List.of(report(revised, 2, 156), report(revised, 1, 56)), now + 1);
			assertEquals(156, total(store.query(revised, revised + 60_000, 60, null, now)));
			assertEquals(895, total(store.query(BASE + 2_700_000, BASE + HOUR, 900, null, now)));
			assertEquals(120, total(store.query(BASE, BASE + 900_000, 900, null, now)));
			assertEquals(1930, total(store.query(BASE, BASE + HOUR, 3600, null, now)));

			store.ingest(List.of(report(revised, 3, 999)), BASE + 2 * HOUR);
			store.ingest(List.of(report(revised, 3, 999)), BASE + 2 * HOUR);
			assertEquals(1, store.query(BASE, BASE + HOUR, 3600, null, now).lateRejected());
			store.maintain(BASE + 49 * HOUR);
			assertEquals("missing", store.query(revised, revised + 60_000, 60, null, now).buckets().getFirst().status());
			assertEquals(895, total(store.query(BASE + 2_700_000, BASE + HOUR, 900, null, now)));
			store.maintain(BASE + 31 * 24 * HOUR);
			assertEquals("missing", store.query(BASE, BASE + 900_000, 900, null, now).buckets().getFirst().status());
		}
		try (var reopened = new TrafficTrendStore(policy, "cluster")) {
			assertEquals(1930, total(reopened.query(BASE, BASE + HOUR, 3600, null, BASE + 31 * 24 * HOUR)));
			assertThrows(IOException.class, () -> new TrafficTrendStore(policy, "cluster"));
		}
		assertThrows(IOException.class, () -> new TrafficTrendStore(policy, "another-cluster"));
	}

	@Test void refusesAValidJsonPartitionWithACorruptedRollup(@TempDir Path directory) throws Exception {
		var policy = config(directory, TrendConfig.DEFAULT_TIERS);
		try (var store = new TrafficTrendStore(policy, "cluster")) {
			store.ingest(List.of(report(BASE, 1, 7)), BASE + 60_000);
		}
		Path file = directory.resolve(BASE + ".trend.json");
		String saved = Files.readString(file);
		assertTrue(saved.contains("\"total\":7"));
		Files.writeString(file, saved.replace("\"total\":7", "\"total\":8"));
		assertThrows(IOException.class, () -> new TrafficTrendStore(policy, "cluster"));
	}

	@Test void reopensOriginalFormatBeforeOptionalPerformanceFields(@TempDir Path directory) throws Exception {
		Files.writeString(directory.resolve("store.json"), """
				{"format":1,"clusterName":"cluster","allowedLatenessSeconds":900,"resolutions":[60,900,3600]}
				""");
		String row = "{\"startMs\":" + BASE + ",\"nodeId\":\"gateway\",\"revision\":1,\"coveredMs\":60000,\"partial\":false,"
				+ "\"counts\":[{\"series\":{\"metric\":\"HTTP\",\"fromNodeId\":\"gateway\",\"toNodeId\":\"orders\",\"countryCode\":null},\"total\":7}]}";
		String partition = "{\"startMs\":" + BASE + ",\"fine\":[" + row + "],\"middle\":[],\"coarse\":[]}";
		var crc = new CRC32C();
		crc.update(partition.getBytes(StandardCharsets.UTF_8));
		Files.writeString(directory.resolve(BASE + ".trend.json"), "{\"crc32c\":" + crc.getValue() + ",\"partition\":" + partition + "}");
		try (var store = new TrafficTrendStore(config(directory, TrendConfig.DEFAULT_TIERS), "cluster")) {
			assertEquals(7, total(store.query(BASE, BASE + 60_000, 60, "gateway", BASE + 100_000)));
		}
	}

	@Test void metricProjectionRetainsTheReportingNodeAndMeasuredZero(@TempDir Path directory) throws Exception {
		try (var store = new TrafficTrendStore(config(directory, TrendConfig.DEFAULT_TIERS), "cluster")) {
			long end = BASE + 60_000;
			var delivery = new Count(new Series(Metric.EVENTBUS, "orders", "eventbus", null), 3);
			store.ingest(List.of(report(BASE, 1, 7), new Report("eventbus", 60,
					List.of(new Bucket(BASE, 1, 60_000, false, List.of(delivery))))), end);
			assertEquals(3, total(store.query(BASE, end, 60, "eventbus", Metric.EVENTBUS, end)));
			var zero = store.query(BASE, end, 60, "gateway", Metric.EVENTBUS, end).buckets().getFirst();
			assertEquals("reported", zero.status());
			assertTrue(zero.sources().getFirst().counts().isEmpty());
			assertEquals(7, total(store.query(BASE, end, 60, "gateway", end)));
		}
	}

	@Test void globalDiskBudgetPreservesEarlierCommittedPartitions(@TempDir Path directory) throws Exception {
		var policy = new TrendConfig(true, directory.toString(), 16_384, 900, 250, 100, TrendConfig.DEFAULT_TIERS);
		try (var store = new TrafficTrendStore(policy, "cluster")) {
			for (int i = 0; i < 40; i++) {
				long time = BASE + i * HOUR;
				store.ingest(List.of(report(time, 1, i + 1)), time + 60_000);
			}
			long now = BASE + 40 * HOUR;
			var previous = store.query(BASE, BASE + HOUR, 3600, null, now);
			assertTrue(previous.budgetRejected() > 0);
			assertEquals(1, total(previous));
			try (var files = Files.list(directory)) {
				long bytes = 0;
				for (var file : files.toList()) bytes += Files.size(file);
				assertTrue(bytes <= policy.maxDiskBytes());
			}
		}
	}

	@Test void reportsMeasuredZeroAndPreservesCommittedDataOnWriteOrBudgetFailure(@TempDir Path directory) throws Exception {
		var tiers = List.of(new TrendConfig.Tier(60, 172_800, 500), TrendConfig.DEFAULT_TIERS.get(1), TrendConfig.DEFAULT_TIERS.get(2));
		try (var store = new TrafficTrendStore(config(directory, tiers), "cluster")) {
			long now = BASE + 180_000;
			store.ingest(List.of(new Report("gateway", 60, List.of(new Bucket(BASE, 0, 60_000, false, List.of())))), now);
			var range = store.query(BASE, BASE + 120_000, 60, "gateway", now).buckets();
			assertEquals("reported", range.getFirst().status());
			assertTrue(range.getFirst().sources().getFirst().counts().isEmpty());
			assertEquals("missing", range.getLast().status());
			store.ingest(List.of(report(BASE, 1, 2)), now);
			Path blocked = Files.createDirectory(directory.resolve("pending.tmp"));
			try {
				assertThrows(IOException.class, () -> store.ingest(List.of(report(BASE, 2, 7)), now));
				var previous = store.query(BASE, BASE + 60_000, 60, null, now);
				assertEquals(2, total(previous));
				assertEquals(1, previous.ioFailures());
			} finally { Files.delete(blocked); }
			store.ingest(List.of(report(BASE, 2, 7)), now);
			var oversized = new Count(new Series(Metric.HTTP, "gateway", "x".repeat(800), null), 999);
			var tooLarge = List.of(new Report("gateway", 60, List.of(new Bucket(BASE, 3, 60_000, false, List.of(oversized)))));
			assertTrue(store.ingest(tooLarge, now));
			assertTrue(store.ingest(tooLarge, now));
			var committed = store.query(BASE, BASE + HOUR, 3600, null, now);
			assertEquals(7, total(committed));
			assertEquals(1, committed.budgetRejected());
			assertEquals(List.of(new TrafficTrendStore.Impact(BASE, BASE + 60_000, "gateway", "budget")), committed.impacts());
			assertTrue(store.query(BASE, BASE + HOUR, 3600, "other", now).impacts().isEmpty());
		}
	}

	private static TrendConfig config(Path directory, List<TrendConfig.Tier> tiers) {
		return new TrendConfig(true, directory.toString(), 16 * 1024 * 1024, 900, 250, 100, tiers);
	}
	private static Report report(long start, long revision, long total) {
		return new Report("gateway", 60, List.of(new Bucket(start, revision, 60_000, false, List.of(new Count(EDGE, total)))));
	}
	private static long total(TrafficTrendStore.Query result) {
		return result.buckets().getFirst().sources().getFirst().counts().getFirst().total();
	}
}
