package com.approok.core.cluster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.management.MemoryUsage;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.TelemetryConfig.NodeResources;
import com.sun.management.OperatingSystemMXBean;

class NodeResourceSampleTest {
	@Test
	void closingCancelsTimerAndDiscardsAProbeThatFinishesAfterward() throws Exception {
		var reports = new AtomicInteger();
		var running = new CompletableFuture<Thread>();
		var release = new CompletableFuture<Void>();
		try (var scheduler = new ScheduledThreadPoolExecutor(1);
				var sampler = new NodeResourceSample.Sampler(ignored -> reports.incrementAndGet())) {
			scheduler.setRemoveOnCancelPolicy(true);
			var latest = sampler.schedule(scheduler, 1000, "held", () -> {
				running.complete(Thread.currentThread());
				release.join();
				return new NodeResourceSample(123, null, null);
			});
			try {
				var probe = running.get(5, TimeUnit.SECONDS);
				sampler.close();
				sampler.close();
				assertTrue(scheduler.getQueue().isEmpty());
				release.complete(null);
				assertTrue(probe.join(Duration.ofSeconds(5)));
				assertNull(latest.get());
				assertEquals(0, reports.get());
			} finally {
				release.complete(null);
			}
		}
	}

	@Test
	void rejectedSecondTimerCancelsTheFirst() {
		try (var scheduler = new ScheduledThreadPoolExecutor(1) {
			int accepted;
			@Override public ScheduledFuture<?> scheduleWithFixedDelay(Runnable task, long initial, long delay, TimeUnit unit) {
				if (accepted++ == 1) throw new RejectedExecutionException();
				return super.scheduleWithFixedDelay(task, 1, 1, TimeUnit.DAYS);
			}
		}) {
			scheduler.setRemoveOnCancelPolicy(true);
			assertThrows(RejectedExecutionException.class, () ->
					NodeResourceSample.startSampler(new NodeResources(true, true), scheduler, null));
			assertTrue(scheduler.getQueue().isEmpty());
		}
	}

	@Test
	void convertsCpuRatiosAndKeepsRealZeros() {
		var bean = os(method -> switch (method) {
			case "getProcessCpuLoad" -> 0d;
			case "getCpuLoad" -> 0.375;
			case "getTotalMemorySize", "getFreeMemorySize" -> 1_024L;
			default -> throw new AssertionError(method);
		});
		var sample = NodeResourceSample.sample(new NodeResources(true, true), bean,
				() -> new MemoryUsage(-1, 0, 10, 20));
		assertEquals(new NodeResourceSample.Jvm(0d, 0L, 10L, 20L), sample.jvm());
		assertEquals(new NodeResourceSample.Environment(37.5, 0L, 1_024L), sample.environment());
		assertTrue(sample.measuredAt() > 0);
	}

	@Test
	void windowsProcessCpuTimeNormalizesByElapsedTimeAndProcessors() {
		var counter = new NodeResourceSample.ProcessCpuTime();
		assertNull(counter.percent(1_000L, 10_000L, 4));
		assertEquals(25d, counter.percent(2_000L, 11_000L, 4));
		assertEquals(0d, counter.percent(2_000L, 12_000L, 4));
		assertNull(counter.percent(-1L, 13_000L, 4));
		assertNull(counter.percent(3_000L, 14_000L, 4));
	}

	@Test
	void keepsOtherReadingsWhenAMetricIsUnavailable() {
		var bean = os(method -> switch (method) {
			case "getProcessCpuLoad" -> -1d;
			case "getCpuLoad" -> Double.NaN;
			case "getTotalMemorySize" -> 1_024L;
			case "getFreeMemorySize" -> throw new UnsupportedOperationException();
			default -> throw new AssertionError(method);
		});
		var sample = NodeResourceSample.sample(new NodeResources(true, true), bean,
				() -> new MemoryUsage(-1, 10, 20, -1));
		assertEquals(new NodeResourceSample.Jvm(null, 10L, 20L, null), sample.jvm());
		assertEquals(new NodeResourceSample.Environment(null, null, 1_024L), sample.environment());
		var json = new JsonObject(Json.encode(sample));
		assertFalse(json.getJsonObject("jvm").containsKey("heapMaxBytes"));
		assertFalse(json.getJsonObject("environment").containsKey("cpuPercent"));
	}

	@Test
	void onlyReadsTheEnabledGroup() {
		var process = NodeResourceSample.sample(new NodeResources(true, false), os(method -> {
			assertEquals("getProcessCpuLoad", method);
			return 1d;
		}), () -> new MemoryUsage(-1, 1, 2, 3));
		assertEquals(100d, process.jvm().cpuPercent());
		assertNull(process.environment());

		var environment = NodeResourceSample.sample(new NodeResources(false, true), os(method -> switch (method) {
			case "getCpuLoad" -> 0.125;
			case "getTotalMemorySize" -> 1_024L;
			case "getFreeMemorySize" -> 400L;
			default -> throw new AssertionError(method);
		}), () -> { throw new AssertionError("Heap access is disabled"); });
		assertNull(environment.jvm());
		assertEquals(new NodeResourceSample.Environment(12.5, 624L, 1_024L), environment.environment());
	}

	@Test
	void oldHealthResponsesAndDisabledSamplingKeepRuntimeHealth() {
		var legacy = Json.decodeValue("""
				{"nodeId":"older","observedAt":1700000000000,"uptimeMs":0,"javaVersion":"25",
				"osName":"Linux","osArch":"amd64","availableProcessors":2,"hostName":"local"}
				""", NodeHealth.class);
		assertEquals("older", legacy.nodeId());
		assertEquals(2, legacy.availableProcessors());
		assertNull(legacy.resources());
		assertFalse(new JsonObject(Json.encode(legacy)).containsKey("resources"));

		var disabled = NodeHealth.sample("disabled", NodeResourceSample.start(new NodeResources(false, false), null).get());
		assertTrue(disabled.observedAt() > 0);
		assertNull(disabled.resources());
		var resources = new NodeResourceSample(1700000000000L, new NodeResourceSample.Jvm(15d, 10L, 20L, null), null);
		var enabled = NodeHealth.sample("enabled", resources);
		assertEquals(enabled, Json.decodeValue(Json.encode(enabled), NodeHealth.class));
	}

	private static OperatingSystemMXBean os(Function<String, Object> getter) {
		return (OperatingSystemMXBean) Proxy.newProxyInstance(OperatingSystemMXBean.class.getClassLoader(),
				new Class<?>[] {OperatingSystemMXBean.class}, (proxy, method, args) -> getter.apply(method.getName()));
	}
}
