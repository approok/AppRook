package com.approok.management;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.approok.cache.Cache;
import com.approok.core.app.EventBusApplication;
import com.approok.core.app.AppRookApplication;
import com.approok.core.app.AppRookConfig;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.buffer.Buffer;
import com.approok.core.buffer.BufferImpl;
import com.approok.core.eventbus.EventBusMessage;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.tcp.TCPMessageSocket;
import com.approok.core.telemetry.WiTelemetryBatch;
import com.approok.core.telemetry.WiTelemetryJson;
import com.approok.core.telemetry.WiTelemetryMessage;
import com.approok.core.telemetry.WiTelemetryTopics;
import com.approok.core.telemetry.WiTelemetryType;
import com.approok.core.type.AsyncMessageStatus;

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;

class WiTelemetryCollectorWorkerTest {

	private final CompletableFuture<Void> readingBody = new CompletableFuture<>();
	private final CompletableFuture<Void> allowRead = new CompletableFuture<>();
	private TestApplication app;
	private WiTelemetryCollectorService collector;
	private Cache<WiTelemetryMessage> cache;

	@BeforeEach
	void start() throws Exception {
		app = new TestApplication();
		var deployment = new CompletableFuture<AsyncResult<AppRookApplication>>();
		app.deploy(deployment::complete);
		var deployed = deployment.get(5, SECONDS);
		assertTrue(deployed.succeeded(), () -> String.valueOf(deployed.cause()));
		app.captureTimer = true;
		collector = new WiTelemetryCollectorService(app);
		var initialization = new CompletableFuture<AsyncResult<Void>>();
		collector.init(initialization::complete);
		var initialized = initialization.get(5, SECONDS);
		assertTrue(initialized.succeeded(), () -> String.valueOf(initialized.cause()));
		cache = collector.getCache();
	}

	@AfterEach
	void stop() {
		allowRead.complete(null);
		if (collector != null) collector.stop();
		if (app == null) return;
		if (app.caching() != null) app.caching().closeReplication();
		app.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
		app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS).syncUninterruptibly();
	}

	@Test
	void blockedIngestLeavesTheContextFreeAndCoalescesRetentionBeforeTheNextBatch() throws Exception {
		assertTrue(cache.put("node:2", record(2, 1)).succeeded());
		var first = sendBlockedBatchOnContext();
		readingBody.get(5, SECONDS);

		var next = new CompletableFuture<EventBusMessage>();
		var contextProgress = new CompletableFuture<Void>();
		app.runOnContext(ignored -> {
			for (int i = 0; i < 128; i++) app.retentionTick.handle(null);
			request(message(record(2, System.currentTimeMillis())), next);
			contextProgress.complete(null);
		});
		contextProgress.get(5, SECONDS);
		assertFalse(first.isDone());
		assertFalse(next.isDone());

		allowRead.complete(null);
		assertSucceeded(first);
		assertSucceeded(next);
		assertEquals(1, collector.health().ageEvictions());
		assertEquals(Set.of("node:1", "node:2"), cache.store().keySet());
	}

	@Test
	void aPeerSocketAttachedAfterAdmissionDoesNotTurnAPublicationIntoARequest() throws Exception {
		var active = sendBlockedBatchOnContext();
		readingBody.get(5, SECONDS);

		var peerSocket = new TCPMessageSocket();
		try {
			var publication = new ObservedPublication(record(2, System.currentTimeMillis()).setPayload(new JsonObject()));
			app.eventBus().publish(publication.setTopic(WiTelemetryTopics.TELEMETRY_INGEST));
			// The clustered bus attaches a socket after the local dispatch has returned.
			publication.setSocket(peerSocket);
			var localRequest = message(record(3, System.currentTimeMillis()).setPayload(new JsonObject()));
			var response = new CompletableFuture<EventBusMessage>();
			request(localRequest, response);
			localRequest.setSocket(peerSocket);

			allowRead.complete(null);
			assertSucceeded(active);
			assertSucceeded(response);
			assertEquals(0, publication.replies.get());
			assertEquals(Set.of("node:1", "node:2", "node:3"), cache.store().keySet());
		} finally {
			peerSocket.unsafe().closeForcibly();
		}
	}

	@Test
	void saturatedQueueRejectsNewBatchesAndStopCompletesTheOnesStillWaiting() throws Exception {
		var active = sendBlockedBatchOnContext();
		readingBody.get(5, SECONDS);

		var pending = new ArrayList<CompletableFuture<EventBusMessage>>();
		for (int i = 0; i < 128; i++) {
			var reply = new CompletableFuture<EventBusMessage>();
			request(message(record(i + 2, System.currentTimeMillis())), reply);
			if (reply.isDone()) {
				assertEquals("Telemetry collector is busy", reply.get(5, SECONDS).cause().getMessage());
				break;
			}
			pending.add(reply);
		}
		assertTrue(!pending.isEmpty() && pending.size() < 128);

		long failuresBeforePublish = collector.health().writeFailures();
		var rejected = new ObservedPublication(record(200, System.currentTimeMillis()));
		app.eventBus().publish(rejected.setTopic(WiTelemetryTopics.TELEMETRY_INGEST));
		assertEquals(0, rejected.replies.get());
		assertEquals(failuresBeforePublish + 1, collector.health().writeFailures());

		collector.stop();
		assertFalse(app.eventBus().getLocalConsumers().containTopic(WiTelemetryTopics.TELEMETRY_INGEST));
		allowRead.complete(null);
		assertSucceeded(active);
		for (var reply : pending) {
			assertEquals("Telemetry collector stopped", reply.get(5, SECONDS).cause().getMessage());
		}
		assertEquals(Set.of("node:1"), cache.store().keySet());
	}

	@Test
	void invalidBatchReleasesTheOwnedBodyAndReportsFailure() throws Exception {
		var body = Unpooled.copiedBuffer("invalid JSON", StandardCharsets.UTF_8);
		var reply = new CompletableFuture<EventBusMessage>();
		try {
			request(new EventBusMessage("invalid JSON") {
				@Override
				public Buffer getPayload() {
					return new BufferImpl(body);
				}
			}, reply);
			assertEquals("Invalid telemetry batch", reply.get(5, SECONDS).cause().getMessage());
			assertEquals(0, body.refCnt());
			assertEquals(1, collector.health().invalidBatches());
		} finally {
			if (body.refCnt() != 0) body.release();
		}
	}

	private CompletableFuture<EventBusMessage> sendBlockedBatchOnContext() {
		var body = encode(record(1, System.currentTimeMillis()));
		EventBusMessage message;
		try {
			message = new EventBusMessage(body) {
				@Override
				public Buffer getPayload() {
					readingBody.complete(null);
					allowRead.join();
					return super.getPayload();
				}
			};
		} finally {
			body.release();
		}
		var reply = new CompletableFuture<EventBusMessage>();
		app.runOnContext(ignored -> request(message, reply));
		return reply;
	}

	private void request(EventBusMessage message, CompletableFuture<EventBusMessage> reply) {
		app.eventBus().request(message.setTopic(WiTelemetryTopics.TELEMETRY_INGEST), false, true, reply::complete);
	}

	private static void assertSucceeded(CompletableFuture<EventBusMessage> reply) throws Exception {
		var result = reply.get(5, SECONDS);
		assertTrue(result.succeeded(), () -> String.valueOf(result.cause()));
	}

	private static EventBusMessage message(WiTelemetryMessage record) {
		var body = encode(record);
		try {
			return new EventBusMessage(body);
		} finally {
			body.release();
		}
	}

	private static Buffer encode(WiTelemetryMessage record) {
		return WiTelemetryJson.encodeBatch(new WiTelemetryBatch().setSourceNodeId("node").setMessages(List.of(record)));
	}

	private static WiTelemetryMessage record(long seq, long timestamp) {
		return new WiTelemetryMessage().setId("record").setSourceNodeId("node").setSeq(seq).setTimestamp(timestamp)
				.setType(WiTelemetryType.HTTP).setPayload(new JsonObject().put("bytes", "ö".repeat(100)));
	}

	private static final class ObservedPublication extends EventBusMessage {
		private final AtomicInteger replies = new AtomicInteger();

		ObservedPublication(WiTelemetryMessage record) {
			super(message(record));
		}

		@Override
		public ChannelFuture reply(AsyncMessageStatus status, Buffer response, Throwable cause, boolean terminate) {
			replies.incrementAndGet();
			return null;
		}
	}

	private static final class TestApplication extends EventBusApplication {
		private static final long RETENTION_TIMER = Long.MAX_VALUE;
		private boolean captureTimer;
		private Handler<Void> retentionTick;

		TestApplication() {
			super("telemetry-worker-test", AppRookConfig.of(new JsonObject("""
					{"contextThreadCount":1,"workerThreadCount":1,
					 "telemetryConfig":{"schemaVersion":1,"events":{"maxBytes":900,"maxRecords":100}}}
					""")));
		}

		@Override
		public long periodic(Handler<Void> action, long initialDelay, long period) {
			if (!captureTimer) return super.periodic(action, initialDelay, period);
			retentionTick = action;
			return RETENTION_TIMER;
		}

		@Override
		public void cancel(long timerId) {
			if (timerId == RETENTION_TIMER) retentionTick = null;
			else super.cancel(timerId);
		}
	}
}
