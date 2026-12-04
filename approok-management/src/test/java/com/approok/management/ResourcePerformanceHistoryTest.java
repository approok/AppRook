package com.approok.management;

import static com.approok.core.traffic.PerformanceTrendCounters.COVERAGE;
import static com.approok.core.traffic.PerformanceTrendCounters.OBSERVATIONS;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.Json;
import com.approok.core.log.Logger;
import com.approok.core.telemetry.PerformanceHistoryConfig;
import com.approok.core.telemetry.TrendConfig;
import com.approok.core.traffic.HistoryIdentity;
import com.approok.core.traffic.PerformanceTrendCounters.Protocol;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.traffic.ResourcePerformanceCounters;
import com.approok.core.traffic.TrafficTrendCounters;

class ResourcePerformanceHistoryTest {
	@TempDir Path directory;

	@Test void expandsOnlyAStableHttpEndpointOnTheSameNodeAndKeepsTopicsRuntimeScoped() throws Exception {
		var runtime = AppRookConfig.defaultConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var app = new EventBusApplication("resource-history-node", runtime);
		app.logger(Logger.create());
		var storage = new TrendConfig(true, directory.toString(), 1 << 20, 12, 250, 30,
				List.of(new TrendConfig.Tier(1, 10, 1 << 19), new TrendConfig.Tier(5, 20, 1 << 19),
						new TrendConfig.Tier(10, 30, 1 << 19)));
		var config = new PerformanceHistoryConfig(true, true, 16, 16, storage,
				new PerformanceHistoryConfig.Resources(true, true, 16, 16, 1 << 20));
		var detail = new TrendConfig(true, directory.resolve("resource-performance-v1").toString(), 1 << 20,
				storage.allowedLatenessSeconds(), storage.pollIntervalMs(), storage.maxQueryBuckets(), storage.tiers());
		long now = System.currentTimeMillis();
		long from = Math.floorDiv(now - 4_000, 1000) * 1000;
		long to = from + 3_000;
		String listener = "b0000000-0000-0000-0000-000000000001";
		String previous = "a0000000-0000-0000-0000-000000000002";
		String identity = WorkloadIdentity.node(app, true);
		String endpoint = HistoryIdentity.listener("http", "APPLICATION", true, "/api", "localhost", 8201, null);
		String topic = "consumer topic + izleme";
		String topicId = ResourcePerformanceCounters.topicKey(topic);
		try {
			try (var store = new TrafficTrendStore(detail, app.name() + "/resource-performance-v1", 16)) {
				assertFalse(store.ingest(List.of(
						source(from, Protocol.HTTP, "older-runtime", identity, previous, endpoint, 3),
						source(from, Protocol.HTTP, "other-node", HistoryIdentity.hash("different"), previous, endpoint, 8),
						source(from + 1_000, Protocol.HTTP, app.id(), identity, listener, endpoint, 5),
						source(from, Protocol.EVENTBUS, "older-runtime", identity, topicId, null, 6),
						source(from + 1_000, Protocol.EVENTBUS, app.id(), identity, topicId, null, 2)), now));
			}
			try (var history = new ResourcePerformanceHistory(app, config)) {
				var stable = history.query(Protocol.HTTP, app.id(), listener, endpoint, null, from, to, 1);
				assertEquals(List.of(3L, 5L, 0L), stable.buckets().stream().map(PerformanceHistoryService.Point::observations).toList());
				assertEquals("missing", stable.buckets().getLast().coverage());
				assertNull(stable.buckets().getLast().p95Ms());
				var exact = history.query(Protocol.HTTP, app.id(), listener, null, null, from, to, 1);
				assertEquals(List.of(0L, 5L, 0L), exact.buckets().stream().map(PerformanceHistoryService.Point::observations).toList());
				var unknown = history.query(Protocol.HTTP, app.id(), UUID.randomUUID().toString(), endpoint, null, from, to, 1);
				assertTrue(unknown.buckets().stream().allMatch(point -> "missing".equals(point.coverage())));
				assertThrows(IllegalArgumentException.class, () -> history.query(Protocol.HTTP, app.id(), listener,
						HistoryIdentity.hash("another-endpoint"), null, from, to, 1));
				var bus = history.query(Protocol.EVENTBUS, app.id(), null, null, topic, from, to, 1);
				assertEquals(List.of(0L, 2L, 0L), bus.buckets().stream().map(PerformanceHistoryService.Point::observations).toList());
			}
		} finally {
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		}
	}

	@Test void aLargeReportWaitsForTheWorkerWhileTheReceivingEventLoopContinues() throws Exception {
		var runtime = AppRookConfig.defaultConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var app = new EventBusApplication("resource-history-receiver", runtime);
		app.logger(Logger.create());
		var storage = new TrendConfig(true, directory.toString(), 1 << 20, 12, 250, 30,
				List.of(new TrendConfig.Tier(1, 10, 1 << 19), new TrendConfig.Tier(5, 20, 1 << 19),
						new TrendConfig.Tier(10, 30, 1 << 19)));
		var config = new PerformanceHistoryConfig(true, false, 64, 64, storage,
				new PerformanceHistoryConfig.Resources(true, false, 64, 64, 1 << 20));
		var range = new TrafficTrendCounters.Range(1_000, 33_000);
		long[] histogram = new long[PerformanceTrendCounters.BIN_COUNT];
		java.util.Arrays.fill(histogram, 12_345);
		var samples = IntStream.range(1, 33).mapToObj(index -> new ResourcePerformanceCounters.Sample(index * 1000L, 1,
				1000, false, 12_345L * histogram.length, 10, 0, index * 1000L + 1, histogram)).toList();
		var resources = IntStream.range(0, 64).mapToObj(ignored -> new ResourcePerformanceCounters.Resource(Protocol.HTTP,
				UUID.randomUUID().toString(), null, true, samples)).toList();
		var report = new ResourcePerformanceCounters.Report("peer", 1, new PerformanceTrendCounters.Settings(true, false), false, resources);
		var release = new CompletableFuture<Void>();
		var started = new CompletableFuture<Void>();
		var progressed = new CompletableFuture<Void>();
		try (var history = new ResourcePerformanceHistory(app, config)) {
			app.runOnWorker(ignored -> { started.complete(null); release.join(); });
			started.get(5, TimeUnit.SECONDS);
			var response = new CompletableFuture<byte[]>();
			var decoded = history.decodeOnWorker("peer", range, response);
			var encoded = Json.encodeToBuffer(report);
			assertTrue(encoded.length() > 500_000);
			app.runOnContext(ignored -> {
				try { response.complete(ResourcePerformanceHistory.copyReport(encoded)); }
				finally { encoded.release(); }
				app.runOnContext(next -> progressed.complete(null));
			});
			progressed.get(5, TimeUnit.SECONDS);
			assertFalse(decoded.isDone());
			release.complete(null);
			var result = decoded.get(5, TimeUnit.SECONDS);
			assertEquals(64, result.resources().size());
			assertEquals(32, result.resources().getLast().buckets().size());
		} finally {
			release.complete(null);
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
		}
	}

	@Test void successiveBoundedPollsVisitPeersOutsideTheFirstBatch() {
		var members = IntStream.range(0, 21).boxed().toList();
		var rotation = new ResourcePerformanceHistory.PeerRotation();
		var visited = new HashSet<Integer>();
		for (int round = 0; round < 3; round++) {
			var selection = rotation.next(members);
			assertEquals(ResourcePerformanceHistory.PEERS_PER_POLL, selection.size());
			visited.addAll(selection);
		}
		assertEquals(new HashSet<>(members), visited);
	}

	private static TrafficTrendCounters.Report source(long from, Protocol protocol, String node, String identity,
			String resource, String historyKey, long operations) {
		var metric = protocol.metric();
		var key = new ResourcePerformanceCounters.Identity(node, identity, resource, historyKey);
		var coverage = new TrafficTrendCounters.Count(new TrafficTrendCounters.Series(metric, null, null, null, COVERAGE, key), 1_000);
		var observed = new TrafficTrendCounters.Count(new TrafficTrendCounters.Series(metric, null, null, null, OBSERVATIONS), operations, from + 10);
		var bin = new TrafficTrendCounters.Count(new TrafficTrendCounters.Series(metric, null, null, null, 2), operations);
		String id = HistoryIdentity.hash("resource-performance", node, protocol.name(), resource);
		return new TrafficTrendCounters.Report(id, 1, List.of(new TrafficTrendCounters.Bucket(from, 1, 1_000, false, List.of(coverage, observed, bin))));
	}
}
