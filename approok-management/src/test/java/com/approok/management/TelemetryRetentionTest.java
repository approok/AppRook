package com.approok.management;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.approok.cache.Cache;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.WiTelemetryBatch;
import com.approok.core.telemetry.WiTelemetryJson;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryTopics;
import com.approok.core.telemetry.WiTelemetryType;

class TelemetryRetentionTest {
	private static final String NODE = "retention-test";
	private static final long BUDGET = 900;
	private AppRookApplication app;
	private WiTelemetryCollectorService collector;
	private Cache<WiTelemetryMessage> cache;

	@BeforeEach
	void start() throws Exception {
		var runtime = AppRookConfig.of(new JsonObject("""
				{"contextThreadCount":1,"workerThreadCount":1,
				 "telemetryConfig":{"schemaVersion":1,"events":{"maxBytes":900,"maxRecords":100}}}
				"""));
		app = new EventBusApplication("retention-test", runtime);
		var started = new CompletableFuture<AsyncResult<AppRookApplication>>();
		app.deploy(started::complete);
		var deployed = started.get(5, TimeUnit.SECONDS);
		assertTrue(deployed.succeeded(), () -> String.valueOf(deployed.cause()));
		collector = new WiTelemetryCollectorService(app);
		var ready = new CompletableFuture<AsyncResult<Void>>();
		collector.init(ready::complete);
		var initialized = ready.get(5, TimeUnit.SECONDS);
		assertTrue(initialized.succeeded(), () -> String.valueOf(initialized.cause()));
		cache = collector.getCache();
	}

	@AfterEach
	void stop() {
		if (collector != null) collector.stop();
		if (app.caching() != null) app.caching().closeReplication();
		app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
		app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
	}

	@Test
	void oversizedRecordAndOversizedReplacementPreserveStoredRecords() throws Exception {
		long now = System.currentTimeMillis();
		var older = record(1, now - 20, 100);
		var original = record(2, now - 10, 100);
		send(older, original);
		var before = Set.copyOf(cache.store().keySet());
		assertEquals(Set.of(key(1), key(2)), before);

		var oversizedUpdate = record(2, now, 500);
		assertTrue(WiTelemetryJson.recordSizeBytes(oversizedUpdate) > BUDGET);
		send(oversizedUpdate, record(3, now, 500));
		assertEquals(before, cache.store().keySet());
		assertEquals(original.getTimestamp(), cache.store().get(key(2)).getTimestamp());

		var replacement = record(2, now, 260);
		assertTrue(WiTelemetryJson.recordSizeBytes(replacement) < BUDGET);
		assertTrue(WiTelemetryJson.recordSizeBytes(older) + WiTelemetryJson.recordSizeBytes(replacement) > BUDGET);
		send(replacement, replacement);
		assertEquals(Set.of(key(2)), cache.store().keySet());
		assertEquals(replacement.getTimestamp(), cache.store().get(key(2)).getTimestamp());
		long retained = retainedBytes();
		send(replacement);
		assertEquals(retained, retainedBytes());
	}

	@Test
	void concurrentBatchesRetainTheNewestRecordsWithinTheSameBudget() throws Exception {
		long now = System.currentTimeMillis();
		var sent = new ArrayList<WiTelemetryMessage>();
		try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
			var jobs = new ArrayList<java.util.concurrent.Future<Void>>();
			for (int seq = 10; seq < 30; seq++) {
				var record = record(seq, now + seq, 100);
				sent.add(record);
				jobs.add(executor.submit(() -> {
					send(record, record);
					return null;
				}));
			}
			for (var job : jobs) job.get(5, TimeUnit.SECONDS);
		}
		long recordBytes = WiTelemetryJson.recordSizeBytes(sent.getFirst());
		int fitting = (int) (BUDGET / recordBytes);
		assertFalse(cache.store().isEmpty());
		assertEquals(fitting, cache.getSize());
		assertTrue(retainedBytes() <= BUDGET);
		var expected = sent.reversed().stream().limit(fitting).map(WiTelemetryMessage::getSeq).toList();
		assertEquals(expected, cache.store().values().stream()
				.map(WiTelemetryMessage::getSeq).sorted(Comparator.reverseOrder()).toList());
	}

	private long retainedBytes() {
		return cache.store().values().stream().mapToLong(WiTelemetryJson::recordSizeBytes).sum();
	}

	private void send(WiTelemetryMessage... records) throws Exception {
		var batch = new WiTelemetryBatch().setSourceNodeId(NODE).setMessages(Arrays.asList(records));
		var body = WiTelemetryJson.encodeBatch(batch);
		try {
			var reply = new CompletableFuture<EventBusMessage>();
			app.eventBus().request(new EventBusMessage(body).setTopic(WiTelemetryTopics.TELEMETRY_INGEST), false, true, reply::complete);
			var result = reply.get(5, TimeUnit.SECONDS);
			assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
		} finally {
			body.release();
		}
	}

	private static String key(long seq) {
		return NODE + ":" + seq;
	}

	private static WiTelemetryMessage record(long seq, long timestamp, int textLength) {
		return new WiTelemetryMessage().setId("record").setType(WiTelemetryType.HTTP).setSourceNodeId(NODE)
				.setSourceNodeName(NODE).setTimestamp(timestamp).setSeq(seq)
				.setPayload(new JsonObject().put("text", "ö".repeat(textLength)));
	}
}
