package com.approok.management;

import static com.approok.management.ResourceHistoryStore.Metric.PRODUCER_DROPPED_PER_SECOND;
import static com.approok.management.ResourceHistoryStore.Metric.PRODUCER_QUEUE_CAPACITY;
import static com.approok.management.ResourceHistoryStore.Metric.PRODUCER_QUEUE_DEPTH;
import static com.approok.management.ResourceHistoryStore.Metric.PRODUCER_SUBMITTED_PER_SECOND;
import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.cache.InfrastructureHistorySampler.Kind;
import com.approok.cache.InfrastructureHistorySampler.Placement;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.telemetry.WiTelemetry;
import com.approok.core.telemetry.WiTelemetryConfig;
import com.approok.management.ResourceHistoryStore.GaugeReading;
import com.approok.management.ResourceHistoryStore.InfrastructureInput;
import com.approok.management.ResourceHistoryStore.InfrastructureResource;

class ProducerHistoryStoreTest {
	private static final long BASE = 1_800_000_000_000L;

	@Test
	void onlyTheNewPoolStaysActiveAfterReplacementOnTheSameRuntime(@TempDir Path directory) throws Exception {
		var infrastructure = new JsonObject("""
				{"producerHistoryEnabled":true,"sampleIntervalMs":1000,"storage":{"enabled":true,"pollIntervalMs":600}}
				""");
		infrastructure.getJsonObject("storage").put("directory", directory.toString());
		var runtime = AppRookConfig.of(new JsonObject().put("telemetryConfig", new JsonObject()
				.put("schemaVersion", 1).put("infrastructureHistory", infrastructure)
				.put("producer", new JsonObject().put("flushIntervalMs", 60_000))));
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var app = new EventBusApplication("producer-replacement-test", runtime);
		try {
			var started = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(started::complete);
			assertTrue(started.get(5, SECONDS).succeeded());
			try (var service = new InfrastructureHistoryService(app, runtime.getTelemetryConfig().infrastructureHistory())) {
				service.start();
				var first = awaitChoices(service, rows -> rows.size() == 1 && rows.getFirst().active()).getFirst().resource();
				var original = WiTelemetry.get(app);
				WiTelemetry.init(app, new WiTelemetryConfig());
				original.stop();
				var current = awaitChoices(service, rows -> rows.size() == 2
						&& rows.getFirst().active() && !rows.getLast().active()
						&& first.id().equals(rows.getLast().resource().id()));
				assertEquals(first.nodeId(), current.getFirst().resource().nodeId());
				assertEquals(first.id(), current.getLast().resource().id());
				assertNotEquals(first.instanceId(), current.getFirst().resource().instanceId());
			}
		} finally {
			var stopped = new CompletableFuture<AsyncResult<Void>>();
			app.stopApplication(stopped::complete);
			try { assertTrue(stopped.get(5, SECONDS).succeeded()); }
			finally {
				app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
				app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			}
		}
	}

	private static List<InfrastructureHistoryService.Choice> awaitChoices(InfrastructureHistoryService service,
			Predicate<List<InfrastructureHistoryService.Choice>> ready) throws InterruptedException {
		long end = System.nanoTime() + SECONDS.toNanos(6);
		var choices = service.capabilities(Kind.PRODUCER).resources();
		while (!ready.test(choices) && System.nanoTime() < end) {
			Thread.sleep(50);
			choices = service.capabilities(Kind.PRODUCER).resources();
		}
		assertTrue(ready.test(choices));
		return choices;
	}

	@Test
	void preservesGaugeAndRateSemanticsAcrossReplayAndExportsDifferentCounterEpochs(@TempDir Path directory) throws Exception {
		var config = new ResourceHistoryConfig(true, directory.toString(), 1000, 8, 65536, 12, 30,
				List.of(new ResourceHistoryConfig.Tier(1, 30), new ResourceHistoryConfig.Tier(4, 300)));
		var original = new InfrastructureResource("original", "node-a", "orders", "telemetry-producer", Kind.PRODUCER, null, Placement.PRODUCER, "pool-a");
		var replacement = new InfrastructureResource("replacement", "node-a", "orders", "telemetry-producer", Kind.PRODUCER, null, Placement.PRODUCER, "pool-b");
		var data = List.of(new InfrastructureInput(original, 1000, List.of(
				new GaugeReading(1, BASE + 1100, Map.of(PRODUCER_QUEUE_DEPTH, 0.0, PRODUCER_QUEUE_CAPACITY, 2.0,
						PRODUCER_SUBMITTED_PER_SECOND, 4.0, PRODUCER_DROPPED_PER_SECOND, 0.0), false, 1_000_000_000),
				new GaugeReading(2, BASE + 3100, Map.of(PRODUCER_QUEUE_DEPTH, 2.0, PRODUCER_QUEUE_CAPACITY, 2.0,
						PRODUCER_SUBMITTED_PER_SECOND, 0.0, PRODUCER_DROPPED_PER_SECOND, 1.0), false, 2_000_000_000))),
				new InfrastructureInput(replacement, 1000, List.of(new GaugeReading(3, BASE + 4100,
						Map.of(PRODUCER_QUEUE_DEPTH, 0.0, PRODUCER_QUEUE_CAPACITY, 3.0), false))));
		try (var store = new ResourceHistoryStore(config, "producer")) {
			assertTrue(store.ingestInfrastructure(data, BASE + 4300));
		}
		try (var store = new ResourceHistoryStore(config, "producer")) {
			assertTrue(store.ingestInfrastructure(data, BASE + 5100));
			var bucket = store.query(original.id(), BASE, BASE + 4000, 4, BASE + 5100).getFirst().metrics();
			assertEquals(2, bucket.get(PRODUCER_SUBMITTED_PER_SECOND).count());
			assertEquals(4.0 / 3, bucket.get(PRODUCER_SUBMITTED_PER_SECOND).average(), 0.000001);
			assertEquals(2.0 / 3, bucket.get(PRODUCER_DROPPED_PER_SECOND).average(), 0.000001);
			assertEquals(3.0, bucket.get(PRODUCER_DROPPED_PER_SECOND).observedSeconds());
			assertEquals(1.0, bucket.get(PRODUCER_QUEUE_DEPTH).average());
			assertNull(bucket.get(PRODUCER_QUEUE_DEPTH).observedSeconds());
			var restarted = store.query(replacement.id(), BASE + 4000, BASE + 5000, 1, BASE + 5100).getFirst().metrics();
			assertEquals(3.0, restarted.get(PRODUCER_QUEUE_CAPACITY).last());
			assertNull(restarted.get(PRODUCER_SUBMITTED_PER_SECOND));
			assertEquals(2, store.archived().size());
		}
	}
}
