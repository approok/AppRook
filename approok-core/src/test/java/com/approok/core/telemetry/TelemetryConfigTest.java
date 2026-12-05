package com.approok.core.telemetry;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.Json;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;

class TelemetryConfigTest {
	@Test
	void healthLimitsAreOptionalAndValidated() {
		assertEquals(TelemetryConfig.Health.DEFAULT, TelemetryConfig.effectiveHealth(TelemetryConfig.of(new JsonObject("{\"schemaVersion\":1}"))));
		var configured = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"health":{"pollIntervalMs":12000,"maxNodes":12}}
				"""));
		assertEquals(new TelemetryConfig.Health(12000, 24000, 12), configured.health());
		invalid("{\"schemaVersion\":1,\"health\":{\"pollIntervalMs\":499}}", "telemetryConfig.health.pollIntervalMs");
		invalid("{\"schemaVersion\":1,\"health\":{\"staleAfterMs\":2000}}", "telemetryConfig.health.staleAfterMs");
		invalid("{\"schemaVersion\":1,\"health\":{\"maxNodes\":257}}", "telemetryConfig.health.maxNodes");
	}

	@Test
	void resolvesNewThenLegacyThenDefaultPerField() {
		var runtime = AppRookConfig.of(new JsonObject("""
				{
				  "wiTelemetryConfig": {"flushBatchSize": 7, "maxPoolSize": 9, "flushIntervalMs": 250},
				  "telemetryConfig": {"schemaVersion": 1, "producer": {"flushBatchSize": 3}}
				}
				"""));
		var producer = runtime.resolveTelemetryProducer();
		assertEquals(3, producer.getFlushBatchSize());
		assertEquals(9, producer.getMaxPoolSize());
		assertEquals(250, producer.getFlushIntervalMs());
		assertEquals(WiTelemetryTopics.TELEMETRY_INGEST, producer.getCollectorAddress());
		assertEquals(7, runtime.getWiTelemetryConfig().getFlushBatchSize());
		assertEquals(Long.MAX_VALUE, producer.getMaxBatchBytes());
		assertEquals(Long.MAX_VALUE, producer.getMaxPendingBytes());
		assertNull(producer.getEnabledTypes());
		assertEquals(runtime.getTelemetryConfig(), Json.decodeValue(Json.encode(runtime.getTelemetryConfig()), TelemetryConfig.class));
		assertEquals(500, AppRookConfig.defaultConfig().resolveTelemetryProducer().getFlushBatchSize());
	}

	@Test
	void nodeResourceFlagsAreIndependentAndOptional() {
		var legacy = AppRookConfig.of(new JsonObject("{\"telemetryConfig\":{\"schemaVersion\":1}}"));
		assertNull(legacy.getTelemetryConfig().nodeResources());
		var jvm = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"nodeResources":{"jvmEnabled":true}}
				"""));
		assertEquals(new TelemetryConfig.NodeResources(true, false), jvm.nodeResources());
		assertEquals(jvm, Json.decodeValue(Json.encode(jvm), TelemetryConfig.class));
		var environment = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"nodeResources":{"environmentEnabled":true}}
				"""));
		assertEquals(new TelemetryConfig.NodeResources(false, true), environment.nodeResources());
		var fast = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"nodeResources":{"jvmEnabled":true,"sampleIntervalMs":1000}}
				"""));
		assertEquals(new TelemetryConfig.NodeResources(true, false, 1000), fast.nodeResources());
		invalid("{\"schemaVersion\":1,\"nodeResources\":{\"jvmEnabled\":\"true\"}}", "nodeResources.jvmEnabled must be a boolean");
		invalid("{\"schemaVersion\":1,\"nodeResources\":{\"environmentEnabled\":null}}", "nodeResources.environmentEnabled must be a boolean");
		invalid("{\"schemaVersion\":1,\"nodeResources\":{\"sampleIntervalMs\":999}}", "nodeResources.sampleIntervalMs must be at least 1000");
	}

	@Test
	void resourceHistoryIsOptInAndValidatesBudgetAndTierLayout() {
		assertNull(TelemetryConfig.of(new JsonObject().put("schemaVersion", 1)).resourceHistory());
		var defaults = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"resourceHistory":{}}
				"""));
		assertFalse(defaults.resourceHistory().enabled());
		assertFalse(defaults.resourceHistory().gc().enabled());
		var gcOnly = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"resourceHistory":{"enabled":true,"gc":{"enabled":true,"maxPendingSlices":30}}}
				"""));
		assertNull(gcOnly.nodeResources());
		assertTrue(gcOnly.resourceHistory().gc().enabled());
		assertEquals(30, gcOnly.resourceHistory().gc().maxPendingSlices());
		invalid("{\"schemaVersion\":1,\"resourceHistory\":{\"gc\":{\"enabled\":true}}}", "gc.enabled requires resource history");
		assertEquals(ResourceHistoryConfig.DEFAULT_TIERS, defaults.resourceHistory().tiers());
		assertEquals(defaults, Json.decodeValue(Json.encode(defaults), TelemetryConfig.class));
		invalid("{\"schemaVersion\":1,\"resourceHistory\":{\"maxQueryBuckets\":0}}", "resourceHistory.maxQueryBuckets");
		invalid("{\"schemaVersion\":1,\"resourceHistory\":{\"tiers\":[{\"resolutionSeconds\":5,\"retentionSeconds\":30},{\"resolutionSeconds\":8,\"retentionSeconds\":60}]}}",
				"resourceHistory.tiers require increasing divisible resolutions");
	}

	@Test
	void performanceTogglesAreIndependentAndLegacyConfigRemainsOff() {
		assertNull(TelemetryConfig.of(new JsonObject().put("schemaVersion", 1)).performance());
		var configured = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"performance":{"httpEnabled":true,"storage":{"enabled":true,"directory":"performance"}}}
				"""));
		assertTrue(configured.performance().httpEnabled());
		assertFalse(configured.performance().eventBusEnabled());
		assertEquals(configured, Json.decodeValue(Json.encode(configured), TelemetryConfig.class));
		invalid("{\"schemaVersion\":1,\"performance\":{\"eventBusEnabled\":true}}", "performance.storage.enabled is required");
		invalid("{\"schemaVersion\":1,\"performance\":{\"maxPendingBuckets\":129}}", "performance.maxPendingBuckets");
	}

	@Test
	void infrastructureHistoryTogglesAreIndependentAndValidateTheSamplingWindow() {
		assertNull(TelemetryConfig.of(new JsonObject().put("schemaVersion", 1)).infrastructureHistory());
		var configured = TelemetryConfig.of(new JsonObject("""
				{"schemaVersion":1,"infrastructureHistory":{"queuesEnabled":true,
				"storage":{"enabled":true,"directory":"infrastructure"}}}
				"""));
		assertTrue(configured.infrastructureHistory().queuesEnabled());
		assertFalse(configured.infrastructureHistory().cachesEnabled());
		assertEquals(configured, Json.decodeValue(Json.encode(configured), TelemetryConfig.class));
		invalid("{\"schemaVersion\":1,\"infrastructureHistory\":{\"cachesEnabled\":true}}", "infrastructureHistory.storage.enabled is required");
		invalid("{\"schemaVersion\":1,\"infrastructureHistory\":{\"maxResourcesPerNode\":65}}", "infrastructureHistory.maxResourcesPerNode");
		invalid("""
				{"schemaVersion":1,"infrastructureHistory":{"cachesEnabled":true,"sampleIntervalMs":1000,
				"storage":{"enabled":true,"directory":"infrastructure","pollIntervalMs":8000}}}
				""", "infrastructureHistory.storage.pollIntervalMs");
	}

	@Test
	void rejectsInvalidVersionLimitsAndUnavailableFeatures() {
		invalid("{\"producer\":{}}", "telemetryConfig.schemaVersion");
		invalid("{\"schemaVersion\":2}", "telemetryConfig.schemaVersion");
		invalid("{\"schemaVersion\":1,\"trends\":{\"enabled\":true}}", "telemetryConfig.trends.directory is required");
		invalid("{\"schemaVersion\":1,\"historicalIp\":{\"enabled\":true}}", "telemetryConfig.historicalIp is unsupported");
		invalid("{\"schemaVersion\":1,\"events\":{\"maxBytes\":0}}", "telemetryConfig.events.maxBytes must be positive");
		invalid("{\"schemaVersion\":1,\"events\":{\"maxRecords\":1.5}}", "telemetryConfig.events.maxRecords");
		invalid("{\"schemaVersion\":1,\"producer\":{\"enabledTypes\":[\"INVALID\"]}}", "telemetryConfig.producer.enabledTypes");
	}

	@Test
	void normalApplicationBootstrapFiltersTypesAndAppliesProducerByteLimits() throws Exception {
		var runtime = AppRookConfig.of(new JsonObject("""
				{
				  "contextThreadCount": 1, "workerThreadCount": 1,
				  "telemetryConfig": {
				    "schemaVersion": 1,
				    "producer": {
				      "collectorAddress": "test.telemetry", "flushIntervalMs": 60000, "enabledTypes": ["HTTP"],
				      "maxBatchBytes": 600, "maxPendingBytes": 850
				    }
				  }
				}
				"""));
		var app = new EventBusApplication("test", runtime);
		WiTelemetryPool pool = null;
		try {
			var startup = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(startup::complete);
			var result = startup.get(5, TimeUnit.SECONDS);
			assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
			pool = WiTelemetry.get(app);
			assertEquals(Set.of(WiTelemetryType.HTTP), pool.getConfig().getEnabledTypes());
			var batches = new java.util.ArrayList<WiTelemetryBatch>();
			var wireSizes = new java.util.ArrayList<Integer>();
			app.eventBus().consumer("test.telemetry", incoming -> {
				var body = incoming.getPayload();
				try {
					wireSizes.add(body.length());
					batches.add(WiTelemetryJson.decodeBatch(body));
				} finally {
					body.release();
				}
			});

			var sample = new JsonObject().put("text", "ö".repeat(96));
			pool.publish("ignored", WiTelemetryType.EVENTBUS, sample);
			pool.publish("first", WiTelemetryType.HTTP, sample);
			pool.publish("second", WiTelemetryType.HTTP, sample);
			pool.publish("over-pending-budget", WiTelemetryType.HTTP, sample);
			pool.flush(null);
			pool.flush(null);
			pool.flush(null);
			assertEquals(java.util.List.of("first", "second"), batches.stream()
					.flatMap(batch -> batch.getMessages().stream()).map(WiTelemetryMessage::getId).toList());
			assertEquals(2, wireSizes.size());
			assertTrue(wireSizes.stream().allMatch(bytes -> bytes <= 600));
		} finally {
			if (pool != null) pool.stop();
			app.caching().closeReplication();
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
		}
	}

	private static void invalid(String json, String detail) {
		var error = assertThrows(JsonDecodeException.class, () -> TelemetryConfig.of(new JsonObject(json)));
		assertTrue(error.getMessage().contains(detail), error.getMessage());
	}
}
