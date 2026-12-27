package com.approok.management;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.AppRookClusterTelemetryProducer;
import com.approok.core.telemetry.AppRookTelemetry;
import com.approok.core.telemetry.AppRookTelemetryBatch;
import com.approok.core.telemetry.AppRookTelemetryConfig;
import com.approok.core.telemetry.AppRookTelemetryJson;
import com.approok.core.telemetry.AppRookTelemetryMessage;
import com.approok.core.telemetry.AppRookTelemetryPool;
import com.approok.core.telemetry.AppRookTelemetryTopics;
import com.approok.core.telemetry.AppRookTelemetryType;
import com.approok.core.telemetry.WiTelemetryPool;
import com.approok.core.telemetry.payload.AppRookClusterNodeSnapshot;
import com.approok.core.telemetry.payload.AppRookClusterSnapshotTelemetry;
import com.approok.management.consumer.LegacyTelemetryConsumer;

public class TelemetryConsumerCompatibilityTest {

	/**
	 * Binary check for a separately compiled consumer. Compile only LegacyTelemetryConsumer.java
	 * with --release 21 and the previous release's dependencies. Put that output directory first
	 * on the candidate test classpath, remove the previous release's JARs, and pass the directory
	 * as the sole argument. The ordinary JUnit run checks recompilation against the candidate.
	 */
	public static void main(String[] args) throws Exception {
		if (args.length != 1) throw new IllegalArgumentException("Expected the precompiled consumer directory");
		var loaded = origin(LegacyTelemetryConsumer.class);
		assertTrue(Files.isSameFile(Path.of(args[0]), loaded),
				() -> "Unexpected consumer origin " + loaded);
		assertFalse(Files.isSameFile(loaded, origin(TelemetryConsumerCompatibilityTest.class)),
				"The consumer was loaded from the candidate test output");
		assertTrue(Files.isSameFile(origin(AppRookTelemetryPool.class), origin(WiTelemetryPool.class)),
				"Core classes came from different artifacts");
		assertTrue(Files.isSameFile(origin(AppRookTelemetryCollectorService.class), origin(WiTelemetryCollectorService.class)),
				"Management classes came from different artifacts");
		new TelemetryConsumerCompatibilityTest().legacyConsumerRelaysAndReadsAnAppRookClusterSnapshot();
	}

	private static Path origin(Class<?> type) throws Exception {
		return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
	}

	@Test
	void legacyConsumerRelaysAndReadsAnAppRookClusterSnapshot() throws Exception {
		LegacyTelemetryConsumer.checkPublishedConstants();
		var runtime = AppRookConfig.of(new JsonObject("""
				{"contextThreadCount":1,"workerThreadCount":1,"wiTelemetryConfig":{"flushIntervalMs":60000}}
				"""));
		var app = new EventBusApplication("telemetry-consumer", runtime);
		try {
			var deployed = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(deployed::complete);
			var started = deployed.get(5, SECONDS);
			assertTrue(started.succeeded(), () -> String.valueOf(started.cause()));
			AppRookTelemetry.get(app).stop();

			var original = LegacyTelemetryConsumer.start(app);
			assertSame(original, AppRookTelemetry.get(app));
			original.stop();
			AppRookTelemetryPool current = AppRookTelemetry.init(app,
					new AppRookTelemetryConfig().setFlushIntervalMs(60_000));
			LegacyTelemetryConsumer.publishSnapshot(app);
			assertEquals(0, current.health().pendingRecords(), "A standalone runtime has no cluster to publish");

			var collector = LegacyTelemetryConsumer.collector(app);
			try {
				LegacyTelemetryConsumer.initialize(collector);
				relaySnapshot(app);
				var observed = LegacyTelemetryConsumer.readNode(collector, "source:9");
				assertEquals("member", observed.getId());
				assertEquals("İstanbul", observed.getName());
			} finally {
				collector.stop();
			}
		} finally {
			var pool = AppRookTelemetry.get(app);
			if (pool != null) pool.stop();
			if (app.caching() != null) app.caching().closeReplication();
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}

	private static void relaySnapshot(EventBusApplication app) throws Exception {
		long now = System.currentTimeMillis();
		var node = new AppRookClusterNodeSnapshot().setId("member").setName("İstanbul").setLocal(true);
		var snapshot = new AppRookClusterSnapshotTelemetry().setClusterName("local").setTimestamp(now)
				.setNodes(List.of(node));
		var sample = new AppRookTelemetryMessage().setId(AppRookClusterTelemetryProducer.TELEMETRY_ID)
				.setType(AppRookTelemetryType.CLUSTER).setSourceNodeId("source").setSeq(9).setTimestamp(now)
				.setPayload(new JsonObject(Json.encode(snapshot)));
		var body = AppRookTelemetryJson.encodeBatch(new AppRookTelemetryBatch().setBatchId("single")
				.setSourceNodeId("source").setCreatedAt(now).setMessages(List.of(sample)));
		try {
			var forwarded = LegacyTelemetryConsumer.relay(body);
			try {
				var reply = new CompletableFuture<EventBusMessage>();
				app.eventBus().request(new EventBusMessage(forwarded).setTopic(AppRookTelemetryTopics.TELEMETRY_INGEST),
						false, true, reply::complete);
				var result = reply.get(5, SECONDS);
				assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
			} finally {
				forwarded.release();
			}
		} finally {
			body.release();
		}
	}
}
