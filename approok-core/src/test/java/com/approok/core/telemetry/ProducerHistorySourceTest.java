package com.approok.core.telemetry;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.approok.core.Context;
import com.approok.core.app.AppRookConfig;
import com.approok.core.json.JsonObject;

class ProducerHistorySourceTest {
	private static final long BASE = 1_800_000_000_000L;
	private static final long SECOND = 1_000_000_000L;

	@Test
	void closingDoesNotBlockTheContextOrAcceptAnInFlightPoolSnapshot() throws Exception {
		var runtime = new AppRookConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var context = new Context(runtime) {};
		var hold = new AtomicBoolean();
		var calls = new AtomicInteger();
		var entered = new CountDownLatch(1);
		var release = new CountDownLatch(1);
		var pool = new WiTelemetryPool(context, new WiTelemetryConfig()) {
			@Override public State health() {
				calls.incrementAndGet();
				if (hold.get()) {
					entered.countDown();
					try { release.await(); }
					catch (InterruptedException stopped) {
						Thread.currentThread().interrupt();
						throw new IllegalStateException(stopped);
					}
				}
				return super.health();
			}
		};
		var history = new ProducerHistorySource(1000);
		try (var executor = Executors.newSingleThreadExecutor()) {
			assertEquals(pool.getConfig().getMaxPoolSize(), history.sample(pool).capacity());
			hold.set(true);
			var inFlight = CompletableFuture.supplyAsync(() -> history.sample(pool), executor);
			try {
				assertTrue(entered.await(5, SECONDS));
				var contextMarker = new CompletableFuture<Void>();
				context.runOnContext(ignored -> history.close());
				context.runOnContext(ignored -> contextMarker.complete(null));
				contextMarker.get(5, SECONDS);
				assertEquals(1, release.getCount());
			} finally { release.countDown(); }
			assertNull(inFlight.get(5, SECONDS));
			assertNull(history.sample(pool));
			assertNull(history.observe(pool, new WiTelemetryPool.State(0, null, 0, 0, null, null,
					new WiTelemetryPool.Drops(0, 0, 0, 0, 0, 0)), SECOND, BASE));
			assertEquals(2, calls.get());
		} finally {
			context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}

	@Test
	void capturesExistingPoolCountersAndSeparatesPoolReplacementAndCounterResets() {
		var runtime = new AppRookConfig();
		runtime.setContextThreadCount(1);
		runtime.setWorkerThreadCount(1);
		var context = new Context(runtime) {};
		context.setId("orders");
		context.setName("orders");
		try {
			var history = new ProducerHistorySource(1000);
			var firstPool = new WiTelemetryPool(context, new WiTelemetryConfig().setMaxPoolSize(2));
			var first = history.observe(firstPool, firstPool.health(), SECOND, BASE);
			assertEquals(0, first.depth());
			assertEquals(2, first.capacity());
			assertNull(first.rates());

			for (int i = 0; i < 3; i++) firstPool.publish("orders.status", WiTelemetryType.HTTP, new JsonObject().put("status", 200));
			var full = history.observe(firstPool, firstPool.health(), SECOND * 2, BASE + 1000);
			assertEquals(first.instanceId(), full.instanceId());
			assertEquals(2, full.depth());
			assertEquals(new ProducerHistorySource.Window(SECOND, 0, 1), full.rates());
			var unchanged = history.observe(firstPool, firstPool.health(), SECOND * 3, BASE + 2000);
			assertEquals(new ProducerHistorySource.Window(SECOND, 0, 0), unchanged.rates());

			var replacement = new WiTelemetryPool(context, new WiTelemetryConfig().setMaxPoolSize(3));
			var restarted = history.observe(replacement, replacement.health(), SECOND * 4, BASE + 3000);
			assertNotEquals(first.instanceId(), restarted.instanceId());
			assertEquals(3, restarted.capacity());
			assertNull(restarted.rates());

			var advanced = new WiTelemetryPool.State(1, null, 1, 2, BASE, BASE, new WiTelemetryPool.Drops(0, 2, 3, 5, 7, 11));
			var observed = history.observe(replacement, advanced, SECOND * 5, BASE + 4000);
			assertEquals(new ProducerHistorySource.Window(SECOND, 2, 28), observed.rates());
			var reset = history.observe(replacement, replacement.health(), SECOND * 6, BASE + 5000);
			assertNotEquals(restarted.instanceId(), reset.instanceId());
			assertNull(reset.rates());
			var delayed = history.observe(replacement, replacement.health(), SECOND * 10, BASE + 9000);
			assertEquals(reset.instanceId(), delayed.instanceId());
			assertNull(delayed.rates());
			assertEquals(0, delayed.depth());
		} finally {
			context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}
}
