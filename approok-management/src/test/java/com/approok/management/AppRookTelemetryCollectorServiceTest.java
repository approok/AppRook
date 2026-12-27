package com.approok.management;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.AppRookClusterTelemetryProducer;
import com.approok.core.telemetry.AppRookTelemetryTopics;
import com.approok.core.telemetry.AppRookTelemetryType;
import com.approok.core.telemetry.WiTelemetryBatch;
import com.approok.core.telemetry.WiTelemetryJson;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryTopics;
import com.approok.core.telemetry.WiTelemetryType;

class AppRookTelemetryCollectorServiceTest {

	@Test
	void collectsLegacyClusterBatchesOnTheExistingTopicAndCleansUp() throws Exception {
		var runtime = AppRookConfig.of(new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1));
		var app = new EventBusApplication("collector-name-test", runtime);
		try {
			var started = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(started::complete);
			var deployment = started.get(5, SECONDS);
			assertTrue(deployment.succeeded(), () -> String.valueOf(deployment.cause()));

			WiTelemetryCollectorService collector = new AppRookTelemetryCollectorService(app);
			try {
				var ready = new CompletableFuture<AsyncResult<Void>>();
				collector.init(ready::complete);
				var initialized = ready.get(5, SECONDS);
				assertTrue(initialized.succeeded(), () -> String.valueOf(initialized.cause()));
				assertEquals("system.telemetry.messages", AppRookTelemetryCollectorService.CACHE_TELEMETRY_MESSAGES);

				var sample = new WiTelemetryMessage().setId("cluster.snapshot").setType(WiTelemetryType.CLUSTER)
						.setSourceNodeId("test-node").setSeq(7).setTimestamp(System.currentTimeMillis())
						.setPayload(new JsonObject().put("clusterName", "local"));
				var body = WiTelemetryJson.encodeBatch(new WiTelemetryBatch().setSourceNodeId("test-node")
						.setMessages(List.of(sample)));
				try {
					var reply = new CompletableFuture<EventBusMessage>();
					app.eventBus().request(new EventBusMessage(body).setTopic(WiTelemetryTopics.TELEMETRY_INGEST),
							false, true, reply::complete);
					var result = reply.get(5, SECONDS);
					assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
				} finally {
					body.release();
				}
				var stored = collector.getCache().store().get("test-node:7");
				assertEquals(AppRookClusterTelemetryProducer.TELEMETRY_ID, stored.getId());
				assertSame(AppRookTelemetryType.CLUSTER, stored.getType());
				assertEquals("local", stored.getPayload().getString("clusterName"));
			} finally {
				collector.stop();
			}
			assertFalse(app.eventBus().getLocalConsumers().containTopic(AppRookTelemetryTopics.TELEMETRY_INGEST));
		} finally {
			if (app.caching() != null) app.caching().closeReplication();
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}
}
