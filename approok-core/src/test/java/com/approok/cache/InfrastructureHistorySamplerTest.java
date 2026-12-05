package com.approok.cache;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.approok.cache.InfrastructureHistorySampler.Report;
import com.approok.cache.InfrastructureHistorySampler.Sample;
import com.approok.core.Context;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.InfrastructureHistoryConfig;
import com.approok.core.telemetry.ResourceHistoryConfig;
import com.approok.core.type.CacheMode;

class InfrastructureHistorySamplerTest {
	@Test
	void pagesUnicodeReportsWithoutDroppingOrSkippingSamples(@TempDir Path directory) {
		var caching = new Caching((Context) null);
		for (int index = 0; index < 64; index++) {
			String name = "𐐀".repeat(126) + "%02d".formatted(index);
			assertTrue(InfrastructureHistorySampler.validName(name));
			var cache = new Cache<Integer>(null, null);
			cache.setName(name);
			cache.config = new CacheConfig<Integer>(name).setCacheMode(CacheMode.LOCAL);
			cache.store().put(index, index);
			caching.getCaches().put(name, cache);
		}
		var config = new InfrastructureHistoryConfig(false, true, 1000, 64,
				new ResourceHistoryConfig(true, directory.toString(), 1000, 8, 65536, 448, 30, ResourceHistoryConfig.DEFAULT_TIERS), true);
		try (var scheduler = new ControlledScheduler();
				var sampler = InfrastructureHistorySampler.start(caching, config, scheduler)) {
			for (int index = 0; index < 8; index++) scheduler.sample.run();
			var combined = sampler.page("local", 1, 1, true);
			try {
				assertTrue(combined.length() <= InfrastructureHistorySampler.MAX_REPORT_BYTES);
				var sample = Json.decodeValue(combined, Report.class).samples().getFirst();
				assertEquals(64, sample.resources().size());
				assertEquals(64, sample.cacheRates().size());
			} finally { combined.release(); }
			var received = new ArrayList<Sample>();
			var widths = new ArrayList<Integer>();
			long cursor = 0;
			for (int poll = 0; poll < 8 && cursor < 8; poll++) {
				var page = samplePage(sampler, cursor);
				assertEquals(1L, page.firstSequence());
				assertFalse(page.samples().isEmpty());
				assertEquals(cursor + 1, page.samples().getFirst().sequence());
				assertEquals(page.samples().getLast().sequence(), page.cursor());
				assertEquals(page.cursor() < 8, page.hasMore());
				page.samples().forEach(sample -> {
					assertEquals(64, sample.resources().size());
					assertTrue(sample.resources().stream().allMatch(resource -> caching.getCaches().containsKey(resource.name()) && resource.entries() == 1));
				});
				received.addAll(page.samples());
				widths.add(page.samples().size());
				cursor = page.cursor();
			}
			assertEquals(LongStream.rangeClosed(1, 8).boxed().toList(), received.stream().map(Sample::sequence).toList());
			assertTrue(widths.size() > 1);
			int start = 0;
			for (int width : widths) {
				int end = start + width;
				if (end < received.size()) {
					var oversized = Json.encodeToBuffer(new Report("local", new InfrastructureHistorySampler.Settings(false, true, 1000),
							1, received.get(end).sequence(), received.subList(start, end + 1), end + 1 < received.size()));
					try { assertTrue(oversized.length() > InfrastructureHistorySampler.MAX_REPORT_BYTES); }
					finally { oversized.release(); }
				}
				start = end;
			}
			assertTrue(samplePage(sampler, cursor).samples().isEmpty());
			sampler.close();
			assertTrue(scheduler.task.isCancelled());
			scheduler.sample.run(); // A runnable already dispatched at close must not append.
			var stopped = samplePage(sampler, cursor);
			assertEquals(cursor, stopped.cursor());
			assertTrue(stopped.samples().isEmpty());
		}
	}

	@Test
	void cacheRatesRequireNegotiationAndKeepTheExistingStorageWireShape(@TempDir Path directory) {
		var caching = new Caching((Context) null);
		var cache = new Cache<Integer>(null, null);
		cache.setName("items");
		cache.config = new CacheConfig<Integer>("items").setCacheMode(CacheMode.LOCAL);
		caching.getCaches().put(cache.getName(), cache);
		var storage = new ResourceHistoryConfig(true, directory.toString(), 1000, 8, 65536, 448, 30,
				ResourceHistoryConfig.DEFAULT_TIERS);
		assertFalse(new InfrastructureHistoryConfig(false, true, 1000, 8, storage).cacheRatesEnabled());
		var config = new InfrastructureHistoryConfig(false, true, 1000, 8, storage, true);
		try (var scheduler = new ControlledScheduler();
				var sampler = InfrastructureHistorySampler.start(caching, config, scheduler)) {
			scheduler.sample.run();
			cache.get("missing");
			scheduler.sample.run();
			scheduler.sample.run();
			var legacy = sampler.page("node", 0, 8);
			var optedIn = sampler.page("node", 0, 8, true);
			try {
				String original = legacy.toString();
				assertFalse(original.contains("cacheRates"));
				assertEquals(3, Json.decodeValue(legacy, Report.class).samples().size());
				var report = Json.decodeValue(optedIn, Report.class);
				assertTrue(report.settings().cacheRatesEnabled());
				assertTrue(report.samples().getFirst().cacheRates().isEmpty());
				var measured = report.samples().get(1).cacheRates().getFirst();
				assertEquals(1, measured.reads());
				assertEquals(0, measured.writes());
				assertTrue(measured.observedNanos() > 0);
				assertEquals(0, report.samples().getLast().cacheRates().getFirst().reads());
				assertEquals(0, report.samples().getLast().resources().getFirst().entries());
			} finally {
				optedIn.release();
				legacy.release();
			}
		}
	}

	@Test
	void ratesUseTheirOwnEndBucketWhenStorageSamplingCrossesASecond(@TempDir Path directory) {
		long boundary = 1_800_000_001_000L;
		var wallTime = new AtomicLong(boundary - 1);
		var crossing = new AtomicBoolean();
		var caching = new Caching((Context) null);
		var cache = new Cache<Integer>(null, null) {
			@Override public ConcurrentHashMap<Object, Integer> store() {
				if (crossing.get()) wallTime.set(boundary + 1);
				return super.store();
			}
		};
		cache.setName("items");
		cache.config = new CacheConfig<Integer>("items").setCacheMode(CacheMode.LOCAL);
		caching.getCaches().put(cache.getName(), cache);
		var config = new InfrastructureHistoryConfig(false, true, 1000, 8,
				new ResourceHistoryConfig(true, directory.toString(), 1000, 8, 65536, 448, 30, ResourceHistoryConfig.DEFAULT_TIERS), true);
		try (var scheduler = new ControlledScheduler();
				var sampler = InfrastructureHistorySampler.start(caching, config, scheduler, wallTime::get)) {
			scheduler.sample.run();
			cache.get("missing");
			crossing.set(true);
			scheduler.sample.run();
			var page = sampler.page("node", 1, 1, true);
			Sample gaugeAndRate;
			try { gaugeAndRate = Json.decodeValue(page, Report.class).samples().getFirst(); }
			finally { page.release(); }
			assertEquals(boundary - 1, gaugeAndRate.measuredAt());
			var rate = gaugeAndRate.cacheRates().getFirst();
			assertEquals(boundary + 1, rate.measuredAt());
			assertEquals(boundary, rate.measuredAt() / 1000 * 1000);
			assertEquals(1, rate.reads());
		}
	}

	@Test
	void stoppingStandaloneApplicationClosesTheSamplingSource() throws Exception {
		var runtime = AppRookConfig.of(new JsonObject("""
				{"telemetryConfig":{"schemaVersion":1,"infrastructureHistory":{"cachesEnabled":true,
				"sampleIntervalMs":1000,"storage":{"enabled":true,"directory":"unused-in-standalone"}}}}
				"""));
		var app = new EventBusApplication("infrastructure-history-test", runtime);
		try {
			var started = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(started::complete);
			assertTrue(started.get(5, SECONDS).succeeded());
			var first = request(app, 0);
			long deadline = System.nanoTime() + SECONDS.toNanos(5);
			while (first.samples().isEmpty() && System.nanoTime() < deadline) {
				Thread.sleep(20);
				first = request(app, 0);
			}
			assertTrue(first.settings().cachesEnabled());
			assertFalse(first.samples().isEmpty());
			var stopped = new CompletableFuture<AsyncResult<Void>>();
			app.stopApplication(stopped::complete);
			assertTrue(stopped.get(5, SECONDS).succeeded());
			assertFalse(app.getWorkerEventLoopGroup().isShuttingDown());
			var prior = request(app, first.cursor());
			assertFalse(prior.settings().cachesEnabled());
			assertTrue(prior.samples().isEmpty());
			Thread.sleep(1100);
			var later = request(app, first.cursor());
			assertEquals(prior, later);
		} finally {
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}

	private static Report samplePage(InfrastructureHistorySampler sampler, long cursor) {
		var buffer = sampler.page("local", cursor, InfrastructureHistoryConfig.MAX_REPORT_SAMPLES);
		try {
			assertTrue(buffer.length() <= InfrastructureHistorySampler.MAX_REPORT_BYTES);
			return Json.decodeValue(buffer, Report.class);
		} finally { buffer.release(); }
	}

	private static Report request(EventBusApplication app, long after) throws Exception {
		var result = new CompletableFuture<Report>();
		app.eventBus().requestNoneQueue(InfrastructureHistorySampler.topic(app.id()), new JsonObject().put("after", after), reply -> {
			if (reply.failed()) {
				result.completeExceptionally(reply.cause());
			} else {
				var body = reply.getPayload();
				try { result.complete(Json.decodeValue(body, Report.class)); }
				catch (RuntimeException failure) { result.completeExceptionally(failure); }
				finally { body.release(); }
			}
		});
		return result.get(5, SECONDS);
	}

	private static final class ControlledScheduler extends ScheduledThreadPoolExecutor {
		private Runnable sample;
		private ScheduledFuture<?> task;

		ControlledScheduler() { super(1); }

		@Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable command, long initialDelay, long delay, TimeUnit unit) {
			sample = command;
			task = super.scheduleWithFixedDelay(command, 1, 1, TimeUnit.DAYS);
			return task;
		}
	}
}
