package com.approok.management.consumer;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.approok.core.Context;
import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.buffer.Buffer;
import com.approok.core.json.Json;
import com.approok.core.telemetry.WiClusterTelemetryProducer;
import com.approok.core.telemetry.WiTelemetry;
import com.approok.core.telemetry.WiTelemetryBatch;
import com.approok.core.telemetry.WiTelemetryConfig;
import com.approok.core.telemetry.WiTelemetryJson;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryPool;
import com.approok.core.telemetry.WiTelemetryTopics;
import com.approok.core.telemetry.WiTelemetryType;
import com.approok.core.telemetry.payload.WiClusterNodeSnapshot;
import com.approok.core.telemetry.payload.WiClusterSnapshotTelemetry;
import com.approok.management.WiTelemetryCollectorService;

/**
 * A public-API consumer that can be compiled separately against the previous release.
 * Keep the source independent of the candidate's test harness and new telemetry names.
 */
public final class LegacyTelemetryConsumer {

	private LegacyTelemetryConsumer() {
	}

	public static WiTelemetryCollectorService collector(WiApplication app) {
		return new WiTelemetryCollectorService(app);
	}

	public static void initialize(WiTelemetryCollectorService collector) throws Exception {
		var ready = new CompletableFuture<AsyncResult<Void>>();
		collector.init(ready::complete);
		var result = ready.get(5, TimeUnit.SECONDS);
		if (result.failed()) throw new IllegalStateException("Collector initialization failed", result.cause());
	}

	public static WiTelemetryPool start(Context context) {
		WiTelemetryConfig config = new WiTelemetryConfig().setFlushIntervalMs(60_000)
				.setCollectorAddress(WiTelemetryTopics.TELEMETRY_INGEST);
		return WiTelemetry.init(context, config);
	}

	public static void publishSnapshot(Context context) {
		WiTelemetryPool pool = WiTelemetry.get(context);
		if (!WiTelemetryTopics.TELEMETRY_INGEST.equals(pool.getConfig().getCollectorAddress())) {
			throw new IllegalStateException("Unexpected ingest topic");
		}
		WiClusterTelemetryProducer.publishOnce(context, pool);
	}

	public static WiClusterNodeSnapshot readNode(WiTelemetryCollectorService collector, String key) {
		WiTelemetryMessage record = collector.getCache().store().get(key);
		if (record == null || record.getType() != WiTelemetryType.CLUSTER
				|| !WiClusterTelemetryProducer.TELEMETRY_ID.equals(record.getId())) {
			throw new IllegalStateException("Expected a cluster snapshot at " + key);
		}
		WiClusterSnapshotTelemetry snapshot = Json.decodeValue(record.getPayload().toString(),
				WiClusterSnapshotTelemetry.class);
		WiClusterNodeSnapshot node = snapshot.getNodes().getFirst();
		if (!node.isLocal()) throw new IllegalStateException("Expected the source node");
		return node;
	}

	public static Buffer relay(Buffer incoming) {
		WiTelemetryBatch batch = WiTelemetryJson.decodeBatch(incoming);
		WiTelemetryMessage message = batch.getMessages().getFirst();
		return WiTelemetryJson.encodeBatch(new WiTelemetryBatch().setBatchId(batch.getBatchId())
				.setCreatedAt(batch.getCreatedAt()).setSourceNodeId(batch.getSourceNodeId())
				.setMessages(List.of(message)));
	}

	public static void checkPublishedConstants() throws ReflectiveOperationException {
		// javac inlines these strings. Also read the fields from the runtime classes.
		checkConstant(WiTelemetryTopics.class, "TELEMETRY_INGEST", WiTelemetryTopics.TELEMETRY_INGEST);
		checkConstant(WiTelemetryTopics.class, "TELEMETRY_QUERY", WiTelemetryTopics.TELEMETRY_QUERY);
		checkConstant(WiClusterTelemetryProducer.class, "TELEMETRY_ID", WiClusterTelemetryProducer.TELEMETRY_ID);
		checkConstant(WiTelemetryCollectorService.class, "CACHE_TELEMETRY_MESSAGES",
				WiTelemetryCollectorService.CACHE_TELEMETRY_MESSAGES);
	}

	private static void checkConstant(Class<?> owner, String field, String compiled) throws ReflectiveOperationException {
		if (!compiled.equals(owner.getField(field).get(null))) {
			throw new AssertionError(owner.getName() + "." + field + " changed since compilation");
		}
	}
}
