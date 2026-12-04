package com.approok.management;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonArray;
import com.approok.core.json.JsonObject;
import com.approok.core.log.Logger;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;

class TcpListenerWorkloadHistoryTest {
	@TempDir Path directory;

	@Test void distinguishesIdleResetsGapsAndReboundListeners() throws Exception {
		var app = application();
		long now = System.currentTimeMillis();
		long start = Math.floorDiv(now - 45_000, 15_000) * 15_000;
		String key = "first:listener-a", second = "second:listener-b";
		String identity = "logical-node", stable = "stable-endpoint";
		try (var history = new TcpListenerWorkloadHistory(app, storage(), workload(), "tcp-fixture", 16)) {
			observe(history, "first", identity, row(key, stable, start + 1000, 10_000, 4000, 2, 8, 6));
			observe(history, "first", identity, row(key, stable, start + 6000, 15_120, 4000, 3, 10, 7));
			observe(history, "first", identity, row(key, stable, start + 11000, 5, 4000, 2, 10, 8));
			history.flushClosed(start + 20_000);
			var first = history.query(start, start + 15000, 15, key, null, null, now).get(start);
			assertEquals(1.0, first.readKiBPerSecond().value());
			assertEquals(1, first.readKiBPerSecond().samples());
			assertTrue(first.readKiBPerSecond().partial());
			assertEquals(0.0, first.writeKiBPerSecond().value());
			assertEquals(2, first.writeKiBPerSecond().samples());
			assertEquals(7.0 / 3, first.activeConnections().value());
			assertEquals(2.0, first.openedConnections().value());
			assertEquals(2.0, first.closedConnections().value());

			history.gap("first");
			observe(history, "first", identity, row(key, stable, start + 16000, 100, 100, 0, 2, 2));
			history.flushClosed(start + 35_000);
			var missing = history.query(start + 15000, start + 30000, 15, key, null, identity, now).get(start + 15000);
			assertNull(missing.readKiBPerSecond().value());
			assertNull(missing.openedConnections().value());
			assertTrue(missing.openedConnections().partial());
			assertEquals(0.0, missing.activeConnections().value());

			history.prune(Set.of("second"));
			observe(history, "second", identity, row(second, stable, start + 31000, 0, 0, 0, 0, 0));
			observe(history, "second", identity, row(second, stable, start + 36000, 5120, 10_240, 1, 1, 0));
			history.flushClosed(start + 50_000);
			assertNull(history.query(start, start + 45000, 15, second, null, identity, now).get(start).readKiBPerSecond().value());
			var expanded = history.query(start, start + 45000, 15, second, stable, identity, now);
			assertEquals(1.0, expanded.get(start).readKiBPerSecond().value());
			assertEquals(2.0, expanded.get(start + 30000).writeKiBPerSecond().value());
			assertEquals(1.0, expanded.get(start + 30000).openedConnections().value());
			assertNull(history.query(start, start + 45000, 15, "second:unknown", stable, identity, now)
					.get(start).readKiBPerSecond().value());
		} finally {
			stop(app);
		}
	}

	@Test void tcpDetailsUseTheSnapshotBucketWhileLegacyTotalsUseThePollBucket() throws Exception {
		var app = application();
		long start = floor(System.currentTimeMillis() - 45_000);
		String node = app.id(), key = node + ":listener-a";
		try (var history = new WorkloadHistoryService(app, storage())) {
			recordPoll(history, node, start + 9_990, row(key, null, start + 10_020, 0, 0, 0, 0, 0));
			recordPoll(history, node, start + 14_990, row(key, null, start + 15_020, 5120, 10_240, 1, 1, 0));
			recordPoll(history, node, start + 19_990, row(key, null, start + 20_020, 10_240, 20_480, 0, 1, 1));
			history.record(start + 35_000, start + 35_010, List.of(), Set.of(node));

			var points = history.query(node, start, start + 30_000, 15, "TCP", key, null).buckets();
			var before = points.getFirst();
			var after = points.getLast();
			assertEquals(3.0, before.rates().get(WorkloadHistoryService.Kind.TCP).value());
			assertEquals(3.0, before.resource().value());
			assertNull(before.tcp().readKiBPerSecond().value());
			assertNull(before.tcp().openedConnections().value());
			assertEquals(1.0, after.tcp().readKiBPerSecond().value());
			assertEquals(2.0, after.tcp().writeKiBPerSecond().value());
			assertEquals(2, after.tcp().readKiBPerSecond().samples());
			assertEquals(1.0, after.tcp().openedConnections().value());
			assertEquals(1.0, after.tcp().closedConnections().value());
		} finally {
			stop(app);
		}
	}

	@Test void deltaCoverageUsesObservedDurationAndKeepsExplicitGaps() throws Exception {
		var app = application();
		long now = System.currentTimeMillis();
		long start = floor(now - 30_000);
		String full = "first:full", shortIntervals = "first:short", gap = "first:gap";
		try (var history = new TcpListenerWorkloadHistory(app, storage(), workload(), "tcp-coverage", 16)) {
			observe(history, "first", "node", row(full, null, start - 7_000, 0, 0, 1, 4, 2),
					row(shortIntervals, null, start - 500, 0, 0, 1, 4, 2),
					row(gap, null, start - 14_000, 0, 0, 1, 4, 2));
			observe(history, "first", "node", row(full, null, start + 500, 7680, 7680, 1, 5, 2),
					row(shortIntervals, null, start + 500, 1024, 1024, 1, 5, 2),
					row(gap, null, start + 1_000, 15_360, 15_360, 1, 5, 2));
			observe(history, "first", "node", row(full, null, start + 8_000, 15_360, 15_360, 1, 5, 3),
					row(shortIntervals, null, start + 1_500, 2048, 2048, 1, 5, 3));
			observe(history, "first", "node", row(full, null, start + 15_000, 22_528, 22_528, 1, 5, 3),
					row(shortIntervals, null, start + 2_500, 3072, 3072, 1, 5, 3));
			history.flushClosed(start + 33_000);

			var complete = history.query(start, start + 15_000, 15, full, null, null, now).get(start);
			assertDeltaCoverage(complete, 2, false);
			assertTrue(complete.activeConnections().partial());
			var shortCoverage = history.query(start, start + 15_000, 15, shortIntervals, null, null, now).get(start);
			assertDeltaCoverage(shortCoverage, 3, true);
			assertFalse(shortCoverage.activeConnections().partial());
			var withGap = history.query(start, start + 15_000, 15, gap, null, null, now).get(start);
			assertDeltaCoverage(withGap, 1, true);
		} finally {
			stop(app);
		}
	}

	private static void assertDeltaCoverage(TcpListenerWorkloadHistory.Metrics metrics, int samples, boolean partial) {
		assertEquals(1.0, metrics.readKiBPerSecond().value());
		assertEquals(1.0, metrics.writeKiBPerSecond().value());
		for (var rate : List.of(metrics.readKiBPerSecond(), metrics.writeKiBPerSecond(),
				metrics.openedConnections(), metrics.closedConnections())) {
			assertEquals(samples, rate.samples());
			assertEquals(partial, rate.partial());
		}
	}

	private static void recordPoll(WorkloadHistoryService history, String node, long sampledAt, JsonObject tcp) {
		var sample = new NodeWorkloads(node, new JsonObject().put("consumers", new JsonArray()),
				new JsonObject().put("servers", new JsonArray()), new JsonObject().put("servers", new JsonArray().add(tcp)));
		history.record(sampledAt, tcp.getLong("observedAt") + 5,
				List.of(new WorkloadHistoryService.Observation(node, null, sample)), Set.of(node));
	}

	private static void observe(TcpListenerWorkloadHistory history, String node, String identity, JsonObject... rows) {
		long receivedAt = java.util.Arrays.stream(rows).mapToLong(row -> row.getLong("observedAt")).max().orElseThrow();
		history.observe(node, identity, List.of(rows), receivedAt);
	}

	private static long floor(long time) { return Math.floorDiv(time, 15_000) * 15_000; }

	private static EventBusApplication application() {
		var runtime = AppRookConfig.defaultConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var app = new EventBusApplication("tcp-history-test", runtime);
		app.logger(Logger.create());
		return app;
	}

	private static void stop(EventBusApplication app) throws Exception {
		app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
	}

	private ResourceHistoryConfig storage() {
		return new ResourceHistoryConfig(true, directory.toString(), 5000, 16, 1 << 20, 32, 30,
				ResourceHistoryConfig.DEFAULT_TIERS, ResourceHistoryConfig.Gc.DEFAULT,
				new ResourceHistoryConfig.TcpListenerDetails(true, 1 << 20, 16));
	}

	private TrendConfig workload() {
		return new TrendConfig(true, directory.toString(), 1 << 20, 60, 5000, 30,
				List.of(new TrendConfig.Tier(15, 300, 1 << 19), new TrendConfig.Tier(60, 300, 1 << 19),
						new TrendConfig.Tier(300, 600, 1 << 19)));
	}

	private static JsonObject row(String id, String key, long at, long read, long write, int active, int opened, int closed) {
		return new JsonObject().put("id", id).put("historyKey", key).put("state", "listening").put("observedAt", at)
				.put("bytesRead", read).put("bytesWritten", write).put("activeConnections", active)
				.put("openedConnections", opened).put("closedConnections", closed);
	}
}
