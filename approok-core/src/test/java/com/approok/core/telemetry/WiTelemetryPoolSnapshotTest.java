package com.approok.core.telemetry;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.JsonObject;

class WiTelemetryPoolSnapshotTest {

	@Test
	void changingPublishedPayloadCannotChangeTheQueuedBatch() throws Exception {
		var runtime = AppRookConfig.of(new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1));
		var app = new EventBusApplication("telemetry-snapshot-test", runtime);
		try {
			var deployed = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(deployed::complete);
			var deployment = deployed.get(5, SECONDS);
			assertTrue(deployment.succeeded(), () -> String.valueOf(deployment.cause()));

			int limit = 800;
			var config = new WiTelemetryConfig().setMaxBatchBytes(limit).setMaxPendingBytes(limit);
			var pool = new WiTelemetryPool(app, config);
			var received = new AtomicReference<WiTelemetryBatch>();
			var wireBytes = new AtomicInteger();
			app.eventBus().consumer(config.getCollectorAddress(), msg -> {
				var body = msg.getPayload();
				try {
					wireBytes.set(body.length());
					received.set(WiTelemetryJson.decodeBatch(body));
				} finally {
					body.release();
				}
			});

			var details = new JsonObject().put("value", "épingle");
			var payload = new JsonObject().put("details", details);
			pool.publish("first", WiTelemetryType.HTTP, payload);
			pool.publish("second", WiTelemetryType.HTTP, new JsonObject().put("value", "independent"));
			details.put("value", "x".repeat(limit * 2));
			payload.put("added", true);

			var flushed = new AtomicReference<AsyncResult<Void>>();
			pool.flush(flushed::set);

			assertTrue(flushed.get().succeeded(), () -> String.valueOf(flushed.get().cause()));
			var batch = received.get();
			assertNotNull(batch);
			assertTrue(wireBytes.get() <= limit);
			assertEquals(List.of("first", "second"), batch.getMessages().stream().map(WiTelemetryMessage::getId).toList());
			assertEquals(new JsonObject("{\"details\":{\"value\":\"épingle\"}}").toMap(),
					batch.getMessages().getFirst().getPayload().toMap());
			assertEquals("independent", batch.getMessages().getLast().getPayload().getString("value"));
		} finally {
			if (app.caching() != null) app.caching().closeReplication();
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}
}
