package com.approok.core.telemetry;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.io.ObjectStreamClass;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;

import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.app.EventBusApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.payload.AppRookClusterNodeSnapshot;
import com.approok.core.telemetry.payload.AppRookClusterSnapshotTelemetry;
import com.approok.core.telemetry.payload.WiClusterSnapshotTelemetry;
import com.approok.core.type.NodeType;

class AppRookTelemetryCompatibilityTest {

	@Test
	void domainsKeepTheOriginalEnumIdentityAndNames() {
		AppRookTelemetryType[] domains = { AppRookTelemetryType.CLUSTER, AppRookTelemetryType.EVENTBUS,
				AppRookTelemetryType.TCP, AppRookTelemetryType.HTTP, AppRookTelemetryType.CACHE,
				AppRookTelemetryType.QUEUE_WORKER, AppRookTelemetryType.AUTH };
		assertArrayEquals(WiTelemetryType.values(), domains);
		assertArrayEquals(domains, AppRookTelemetryType.values());
		for (AppRookTelemetryType domain : domains) {
			assertSame(domain, domain.asEnum());
			assertSame(domain, AppRookTelemetryType.valueOf(domain.name()));
			assertSame(domain, WiTelemetryType.values()[domain.ordinal()]);
		}
		assertThrows(IllegalArgumentException.class, () -> AppRookTelemetryType.valueOf("unknown"));
	}

	@Test
	void legacyObjectStreamsKeepTheConcreteBatchMessageAndEnumNames() throws Exception {
		var legacy = new WiTelemetryBatch();
		legacy.getMessages().add(new WiTelemetryMessage().setType(AppRookTelemetryType.CLUSTER));
		var bytes = new ByteArrayOutputStream();
		try (var output = new ObjectOutputStream(bytes)) {
			output.writeObject(legacy);
		}
		try (var input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray()))) {
			var batch = (WiTelemetryBatch) input.readObject();
			var sample = batch.getMessages().getFirst();
			assertEquals("com.approok.core.telemetry.WiTelemetryBatch", batch.getClass().getName());
			assertEquals("com.approok.core.telemetry.WiTelemetryMessage", sample.getClass().getName());
			assertEquals("com.approok.core.telemetry.WiTelemetryType", sample.getType().getDeclaringClass().getName());
			assertEquals(1L, ObjectStreamClass.lookup(batch.getClass()).getSerialVersionUID());
			assertEquals(1L, ObjectStreamClass.lookup(sample.getClass()).getSerialVersionUID());
			assertSame(AppRookTelemetryType.CLUSTER, sample.getType());
		}
	}

	@Test
	void producerSettingsKeepExistingFieldNamesAndLimits() {
		AppRookTelemetryConfig config = new AppRookTelemetryConfig().setMaxPoolSize(12)
				.setFlushBatchSize(3).setFlushIntervalMs(500).setCollectorAddress("local.samples")
				.setMaxBatchBytes(1024).setMaxPendingBytes(4096)
				.setEnabledTypes(Set.of(AppRookTelemetryType.CLUSTER)).validate();
		var legacy = Json.decodeValue(Json.encode(config), WiTelemetryConfig.class);
		assertEquals(12, legacy.getMaxPoolSize());
		assertEquals(3, legacy.getFlushBatchSize());
		assertEquals(500, legacy.getFlushIntervalMs());
		assertEquals("local.samples", legacy.getCollectorAddress());
		assertEquals(1024, legacy.getMaxBatchBytes());
		assertEquals(4096, legacy.getMaxPendingBytes());
		assertEquals(Set.of(WiTelemetryType.CLUSTER), legacy.getEnabledTypes());

		var restored = Json.decodeValue(Json.encode(legacy), AppRookTelemetryConfig.class);
		assertTrue(restored.allows(AppRookTelemetryType.CLUSTER));
		assertFalse(restored.allows(AppRookTelemetryType.HTTP));
		assertThrows(IllegalArgumentException.class, () -> restored.setMaxBatchBytes(0).validate());
		assertEquals("wi-telemetry-ingest", new AppRookTelemetryConfig().getCollectorAddress());
		assertEquals(WiTelemetryTopics.TELEMETRY_INGEST, AppRookTelemetryTopics.TELEMETRY_INGEST);
		assertEquals(WiTelemetryTopics.TELEMETRY_QUERY, AppRookTelemetryTopics.TELEMETRY_QUERY);
	}

	@Test
	void bothNamesShareTheRegisteredPoolAndLegacyOverrides() throws Exception {
		var runtime = AppRookConfig.of(new JsonObject("""
				{"contextThreadCount":1,"workerThreadCount":1,"wiTelemetryConfig":{"flushIntervalMs":60000}}
				"""));
		var app = new EventBusApplication("pool-name-test", runtime);
		try {
			var started = new CompletableFuture<AsyncResult<AppRookApplication>>();
			app.deploy(started::complete);
			var deployment = started.get(5, SECONDS);
			assertTrue(deployment.succeeded(), () -> String.valueOf(deployment.cause()));
			WiTelemetryPool original = WiTelemetry.get(app);
			assertSame(original, AppRookTelemetry.get(app));
			assertEquals(60000, original.getConfig().getFlushIntervalMs());
			original.stop();

			var config = new WiTelemetryConfig() {
				@Override
				public boolean allows(WiTelemetryType type) {
					return type == WiTelemetryType.CLUSTER;
				}
			}.setFlushIntervalMs(60000);
			AppRookTelemetryPool pool = AppRookTelemetry.init(app, config);
			assertSame(config, pool.getConfig());
			assertSame(pool, WiTelemetry.get(app));
			assertSame(pool, AppRookTelemetry.get(app));
			pool.publish("ignored", AppRookTelemetryType.HTTP, new JsonObject());
			WiTelemetry.get(app).publish("accepted", WiTelemetryType.CLUSTER, new JsonObject());
			assertEquals(1, pool.health().pendingRecords());
			AppRookClusterTelemetryProducer.publishOnce(app, pool);
			assertEquals(1, pool.health().pendingRecords());
			long timer = AppRookClusterTelemetryProducer.start(app, pool, 60000, 60000);
			app.cancel(timer);
		} finally {
			var pool = WiTelemetry.get(app);
			if (pool != null) pool.stop();
			if (app.caching() != null) app.caching().closeReplication();
			app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
			app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		}
	}

	@Test
	void bothCodecsReadTheSameBatchWithoutTakingOwnershipOfTheBuffer() {
		AppRookTelemetryMessage sample = new AppRookTelemetryMessage().setId("orders")
				.setType(AppRookTelemetryType.HTTP).setSourceNodeId("node").setSourceNodeName("local")
				.setTimestamp(1234).setSeq(5).setPayload(new JsonObject().put("city", "İstanbul"));
		AppRookTelemetryBatch batch = new AppRookTelemetryBatch().setBatchId("batch")
				.setSourceNodeId("node").setCreatedAt(1235).setMessages(List.of(sample));
		var body = AppRookTelemetryJson.encodeBatch(batch);
		try {
			WiTelemetryBatch legacy = WiTelemetryJson.decodeBatch(body);
			var record = legacy.getMessages().getFirst();
			assertSame(WiTelemetryType.HTTP, record.getType());
			assertEquals("İstanbul", record.getPayload().getString("city"));
			assertEquals(WiTelemetryJson.recordSizeBytes(record), AppRookTelemetryJson.recordSizeBytes(sample));
			assertEquals(WiTelemetryJson.encodeMessages(legacy.getMessages()),
					AppRookTelemetryJson.encodeMessages(List.of(sample)));
			var original = WiTelemetryJson.encodeBatch(legacy);
			try {
				AppRookTelemetryBatch decoded = AppRookTelemetryJson.decodeBatch(original);
				assertEquals("batch", decoded.getBatchId());
				assertEquals("node", decoded.getSourceNodeId());
				assertEquals(1235, decoded.getCreatedAt());
				assertEquals(5, decoded.getMessages().getFirst().getSeq());
				assertArrayEquals(body.getBytes(), original.getBytes());
			} finally {
				original.release();
			}
		} finally {
			body.release();
		}
	}

	@Test
	void clusterSnapshotsRetainTheNamesAndValuesReadByManagement() {
		assertEquals("cluster.snapshot", AppRookClusterTelemetryProducer.TELEMETRY_ID);
		AppRookClusterNodeSnapshot node = new AppRookClusterNodeSnapshot().setId("n1").setName("orders")
				.setNodeType(NodeType.EventBusApp).setJoinTime(123).setLocal(true)
				.setHttpDiscoveryServer(false).setHasHttpEndPoint(true).setHttpRootPath("/orders")
				.setComSocketActive(true);
		AppRookClusterSnapshotTelemetry snapshot = new AppRookClusterSnapshotTelemetry()
				.setClusterName("test").setTimestamp(456).setNodeTypeCounts(Map.of(NodeType.EventBusApp, 1))
				.setNodes(List.of(node));
		var legacy = Json.decodeValue(Json.encode(snapshot), WiClusterSnapshotTelemetry.class);
		assertEquals("test", legacy.getClusterName());
		assertEquals(456, legacy.getTimestamp());
		assertEquals(snapshot.getNodeTypeCounts(), legacy.getNodeTypeCounts());
		assertEquals("/orders", legacy.getNodes().getFirst().getHttpRootPath());
		assertTrue(legacy.getNodes().getFirst().isLocal());
		var restored = Json.decodeValue(Json.encode(legacy), AppRookClusterSnapshotTelemetry.class);
		assertEquals(new JsonObject(Json.encode(snapshot)).toMap(), new JsonObject(Json.encode(restored)).toMap());
	}
}
