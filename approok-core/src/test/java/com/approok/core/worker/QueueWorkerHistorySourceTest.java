package com.approok.core.worker;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.approok.cache.Cache;
import com.approok.cache.CacheConfig;
import com.approok.cache.CacheGroup;
import com.approok.cache.Caching;
import com.approok.cache.InfrastructureHistorySampler;
import com.approok.cache.InfrastructureHistorySampler.CacheRate;
import com.approok.cache.InfrastructureHistorySampler.Kind;
import com.approok.cache.InfrastructureHistorySampler.Placement;
import com.approok.cache.InfrastructureHistorySampler.Report;
import com.approok.cache.InfrastructureHistorySampler.Resource;
import com.approok.cache.InfrastructureHistorySampler.Sample;
import com.approok.cache.InfrastructureHistorySampler.Settings;
import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.Json;
import com.approok.core.telemetry.InfrastructureHistoryConfig;
import com.approok.core.telemetry.ProducerHistorySource;
import com.approok.core.traffic.PerformanceTrendCounters;
import com.approok.core.type.CacheMode;
import com.approok.core.type.QueueEntryStatus;

class QueueWorkerHistorySourceTest {
	@Test
	void recordsOnlyFirstOutcomeOfEachExecutionWithoutChangingLegacyCounters() {
		var meter = new QueueWorkerHistorySource.Activity();
		var cache = new QueueWorkerCache<QueueEntryImpl>() {
			@Override public void setEntryStatus(QueueEntryImpl entry, QueueEntryStatus status) { entry.setStatus(status); }
			@Override public void remove(QueueEntryImpl entry) {}
		};
		var first = QueueWorkerExecution.create(new QueueEntryImpl(), cache);
		first.observe(() -> meter);
		first.fail();
		first.finish();
		first.release();
		var second = QueueWorkerExecution.create(new QueueEntryImpl(), cache);
		second.observe(() -> meter);
		second.release();
		second.observeOutcome(true);
		meter.load(2, 1, 1);
		var window = meter.take("worker", "id", CacheMode.LOCAL, Long.MAX_VALUE, true, 1);
		assertEquals(1, window.completed());
		assertEquals(1, window.failed());
		assertEquals(2, Arrays.stream(window.latency()).sum());
		assertEquals(2L, window.waiting());
		assertEquals(1L, window.running());
		assertEquals(3, cache.getNumberOfFinished().get());
		assertEquals(1, cache.getNumberOfFailed().get());
		var idle = meter.take("worker", "id", CacheMode.LOCAL, Long.MAX_VALUE, true, 2);
		assertEquals(0, idle.completed());
		assertEquals(0, idle.failed());
		assertNull(idle.waiting());
		assertNull(idle.running());
	}

	@Test
	void recordsAnExecutionThatStartedBeforeTheWorkerWasDiscovered() throws Exception {
		var selected = new AtomicReference<QueueWorkerHistorySource.Activity>();
		var cache = new QueueWorkerCache<QueueEntryImpl>() {
			@Override public void remove(QueueEntryImpl entry) {}
		};
		var execution = QueueWorkerExecution.create(new QueueEntryImpl(), cache);
		execution.observe(selected::get);
		Thread.sleep(40);
		var meter = new QueueWorkerHistorySource.Activity();
		selected.set(meter);
		execution.release();
		execution.observeOutcome(true);
		var window = meter.take("worker", "id", CacheMode.LOCAL, Long.MAX_VALUE, true, 1);
		assertEquals(1, window.completed());
		assertEquals(0, window.failed());
		assertEquals(1, cache.getNumberOfFinished().get());
		for (int index = 0; PerformanceTrendCounters.UPPER_BOUNDS_MS.get(index) <= 32; index++)
			assertEquals(0, window.latency()[index]);
		assertEquals(1, Arrays.stream(window.latency()).sum());
	}

	@Test
	void standaloneStoreGroupControlsWhetherAnEmptyQueueIsObserved() throws Exception {
		var runtime = new AppRookConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var registry = new AtomicReference<Caching>();
		var context = new Context(runtime) {
			@Override public Caching caching() { return registry.get(); }
		};
		context.setId("standalone");
		context.setName("standalone");
		registry.set(new Caching(context));
		try {
			var config = new CacheConfig<QueueEntryImpl>("items").setCacheMode(CacheMode.REPLICATED)
					.setCacheGroup(CacheGroup.nodeName("excluded"));
			var initialized = new CompletableFuture<Cache<QueueEntryImpl>>();
			registry.get().createOrGetCache(config, initialized::complete);
			var cache = initialized.get(5, SECONDS);
			var worker = new QueueWorker<QueueEntryImpl>();
			worker.setContext(context);
			worker.setQueueCache(QueueWorkerCache.of(cache));
			worker.setParallelProcessCount(1);
			var meter = new QueueWorkerHistorySource.Activity();
			worker.observeHistory(meter);
			assertFalse(worker.isBusy());
			var missing = meter.take("worker", "id", CacheMode.REPLICATED, Long.MAX_VALUE, worker.loadIsAuthoritative(cache), 0);
			assertNull(missing.waiting());
			assertNull(missing.running());

			config.setCacheGroup(CacheGroup.nodeName("standalone"));
			assertFalse(worker.isBusy());
			var available = meter.take("worker", "id", CacheMode.REPLICATED, Long.MAX_VALUE, worker.loadIsAuthoritative(cache), 0);
			assertEquals(0L, available.waiting());
			assertEquals(0L, available.running());
		} finally {
			registry.get().closeReplication();
			context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}

	@Test
	void oneMaximumUnicodeObservationStillFitsTheTransport() {
		String prefix = "𐐀".repeat(126);
		var storage = IntStream.range(0, 64).mapToObj(i -> new Resource(Kind.CACHE, prefix + "%02d".formatted(i),
				CacheMode.REPLICATED, Placement.PRIMARY, Long.MAX_VALUE, Long.MAX_VALUE)).toList();
		var rates = IntStream.range(0, 64).mapToObj(i -> new CacheRate(prefix + "%02d".formatted(i),
				CacheMode.REPLICATED, 1_800_000_000_000L, 120_000_000_000L, Long.MAX_VALUE, Long.MAX_VALUE)).toList();
		var windows = IntStream.range(0, InfrastructureHistoryConfig.MAX_WORKERS_PER_NODE).mapToObj(i -> {
			long count = Long.MAX_VALUE / 32;
			long[] latency = new long[PerformanceTrendCounters.BIN_COUNT];
			Arrays.fill(latency, count);
			return new QueueWorkerHistorySource.Window(prefix + "%02d".formatted(i), "00000000-0000-4000-8000-00000000000" + i,
					CacheMode.REPLICATED, 1_800_000_000_000L, 120_000_000_000L, Long.MAX_VALUE, Long.MAX_VALUE,
					count * latency.length, 0, latency);
		}).toList();
		var producer = new ProducerHistorySource.Reading("00000000-0000-4000-8000-000000000000", 1_800_000_000_000L, 128, 128,
				new ProducerHistorySource.Window(120_000_000_000L, Long.MAX_VALUE, Long.MAX_VALUE));
		var sample = new Sample(1, 1_800_000_000_000L, false, storage, rates, false, List.of(), false, windows, false, producer, false);
		var report = new Report("node", new Settings(true, true, 60000, true, true, true, true), 1, 1, List.of(sample), false);
		var buffer = Json.encodeToBuffer(report);
		try { assertTrue(buffer.length() <= InfrastructureHistorySampler.MAX_REPORT_BYTES); }
		finally { buffer.release(); }
	}
}
