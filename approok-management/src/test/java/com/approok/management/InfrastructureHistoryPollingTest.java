package com.approok.management;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.cache.CacheConfig;
import com.approok.cache.InfrastructureHistorySampler;
import com.approok.cache.InfrastructureHistorySampler.Kind;
import com.approok.cache.InfrastructureHistorySampler.Report;
import com.approok.cache.InfrastructureHistorySampler.Sample;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.CacheMode;

class InfrastructureHistoryPollingTest {
	@Test
	void oneManagementPollConsumesEveryPageWithinItsSampleBudget(@TempDir Path directory) throws Exception {
		var history = new JsonObject("""
				{"queuesEnabled":false,"cachesEnabled":true,"sampleIntervalMs":1000,"maxResourcesPerNode":64,
				"storage":{"enabled":true,"pollIntervalMs":7000,"maxPendingSamples":8,"maxSeries":128,
				"tiers":[{"resolutionSeconds":1,"retentionSeconds":90},{"resolutionSeconds":7,"retentionSeconds":180}]}}
				""");
		history.getJsonObject("storage").put("directory", directory.toString());
		var runtime = AppRookConfig.of(new JsonObject().put("telemetryConfig", new JsonObject()
				.put("schemaVersion", 1).put("infrastructureHistory", history)));
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var app = new EventBusApplication("infrastructure-pagination-test", runtime);
		try {
			var started = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(started::complete);
			assertTrue(started.get(5, SECONDS).succeeded());
			String prefix = "𐐀".repeat(126);
			for (int index = 0; index < 64; index++) {
				String name = prefix + "%02d".formatted(index);
				var registered = new CompletableFuture<Void>();
				app.caching().createOrGetCache(new CacheConfig<Integer>(name).setCacheMode(CacheMode.LOCAL), cache ->
						registered.complete(null));
				registered.get(5, SECONDS);
			}

			// Prime more samples than fit on one wire page while the same real producer keeps sampling at 1 Hz.
			Thread.sleep(6200);
			var first = request(app, 0, 8);
			var expectedTimes = new HashSet<Long>();
			var captured = new ArrayList<>(first.samples());
			var page = first;
			while (page.hasMore() && captured.size() < 8) {
				page = request(app, page.cursor(), 8 - captured.size());
				captured.addAll(page.samples());
			}
			String resourceName = prefix + "00";
			captured.stream().filter(sample -> sample.resources().stream().anyMatch(resource -> resource.name().equals(resourceName)))
					.map(Sample::measuredAt).forEach(expectedTimes::add);
			assertTrue(expectedTimes.size() >= 6 && expectedTimes.size() > first.samples().size());
			assertTrue(first.hasMore());

			try (var management = new InfrastructureHistoryService(app, runtime.getTelemetryConfig().infrastructureHistory())) {
				management.start();
				long deadline = System.nanoTime() + SECONDS.toNanos(5);
				while (management.health().lastStoredAt() == null && System.nanoTime() < deadline) Thread.sleep(25);
				assertEquals("ok", management.health().state());
				var resource = management.capabilities(Kind.CACHE).resources().stream()
						.filter(option -> option.resource().name().equals(resourceName)).findFirst().orElseThrow().resource();
				long from = Math.floorDiv(expectedTimes.stream().mapToLong(Long::longValue).min().orElseThrow(), 1000) * 1000;
				long to = Math.floorDiv(System.currentTimeMillis(), 1000) * 1000 + 1000;
				var seen = management.query(Kind.CACHE, resource.id(), from, to, 1).buckets().stream()
						.map(bucket -> bucket.metrics().get(ResourceHistoryStore.Metric.CACHE_ENTRIES))
						.filter(value -> value != null && value.last() == 0)
						.map(ResourceHistoryStore.Value::measuredAt).collect(Collectors.toSet());
				assertTrue(seen.containsAll(expectedTimes), "First Management poll must persist every buffered measured zero");
				System.out.printf("Management pagination: 1s sample, 7s poll, first page %d samples, first poll persisted %d consecutive samples%n",
						first.samples().size(), expectedTimes.size());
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

	private static Report request(EventBusApplication app, long after, int remaining) throws Exception {
		var response = new CompletableFuture<Report>();
		app.eventBus().requestNoneQueue(InfrastructureHistorySampler.topic(app.id()), new JsonObject().put("after", after).put("limit", remaining), message -> {
			if (message.failed()) {
				response.completeExceptionally(message.cause());
			} else {
				var body = message.getPayload();
				try { response.complete(Json.decodeValue(body, Report.class)); }
				catch (RuntimeException failure) { response.completeExceptionally(failure); }
				finally { body.release(); }
			}
		});
		return response.get(5, SECONDS);
	}
}
