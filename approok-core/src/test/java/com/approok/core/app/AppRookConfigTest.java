package com.approok.core.app;

import com.approok.core.Context;
import com.approok.core.json.Json;
import com.approok.core.json.JsonDecodeException;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.WiTelemetryConfig;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.Base64;

import static java.util.concurrent.TimeUnit.SECONDS;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

class AppRookConfigTest {

	// Written by ObjectOutputStream with the 9.3.25 Core JAR before the rename.
	private static final String LEGACY_STREAM = """
			rO0ABXNyACFjb20uYXBwcm9vay5jb3JlLmFwcC5XaUxhYnNDb25maWeU0dl18m98YAIACUkAG2NhY2hl
			QWdncmVnYXRlTWF4Q29uY3VycmVudEoAFGNhY2hlSm91cm5hbE1heEJ5dGVzSQASY29udGV4dFRocmVh
			ZENvdW50SQARd29ya2VyVGhyZWFkQ291bnRMABRjYWNoZUFnZ3JlZ2F0ZUxpbWl0c3QAM0xjb20vYXBw
			cm9vay9jYWNoZS9xdWVyeS9hZ2dyZWdhdGUvQWdncmVnYXRlTGltaXRzO0wAGWNhY2hlUGVyc2lzdGVu
			Y2VEaXJlY3Rvcnl0ABJMamF2YS9sYW5nL1N0cmluZztMABNjYWNoZVNuYXBzaG90UG9saWN5dAArTGNv
			bS9hcHByb29rL2NhY2hlL3NuYXBzaG90L1NuYXBzaG90UG9saWN5O0wAD3RlbGVtZXRyeUNvbmZpZ3QA
			LExjb20vYXBwcm9vay9jb3JlL3RlbGVtZXRyeS9UZWxlbWV0cnlDb25maWc7TAARd2lUZWxlbWV0cnlD
			b25maWd0AC5MY29tL2FwcHJvb2svY29yZS90ZWxlbWV0cnkvV2lUZWxlbWV0cnlDb25maWc7eHAAAAAH
			AAAAAAAAIAAAAAADAAAABXNyADFjb20uYXBwcm9vay5jYWNoZS5xdWVyeS5hZ2dyZWdhdGUuQWdncmVn
			YXRlTGltaXRzAAAAAAAAAAECAARKABBtYXhEaXN0aW5jdEJ5dGVzSQASbWF4RGlzdGluY3RFbnRyaWVz
			SQASbWF4RXhlY3V0aW9uTWlsbGlzSgARbWF4U2Nhbm5lZEVudHJpZXN4cAAAAAAAQAAAAABhqAAAB9AA
			AAAAAAAAb3QACW9sZC1jYWNoZXNyACljb20uYXBwcm9vay5jYWNoZS5zbmFwc2hvdC5TbmFwc2hvdFBv
			bGljeQAAAAAAAAABAgAIWgAHZW5hYmxlZEkAFm1heENvbmN1cnJlbnRQdWJsaXNoZXNJABBtYXhQdWJsaX
			NoTWlsbGlzSQAHbWF4Um93c0kAEm1heFNlcmlhbGl6ZWRCeXRlc0oAEG1heFNuYXBzaG90Qnl0ZXNJAA
			xtYXhTbmFwc2hvdHNKAA1tYXhUb3RhbEJ5dGVzeHAAAAAAAQAAE4gAAADeAQAAAAAAAAAEAAAAAAAACAAA
			AAAIAAAAcHA=
			""";

	@Test
	void modernFactoriesKeepDefaultsAndTheExistingJsonContract() {
		assertEquals(0, new AppRookConfig().getContextThreadCount());
		assertEquals(WiLabsConfig.DEFAULT_THREAD_COUNT, AppRookConfig.defaultConfig().getContextThreadCount());
		assertEquals(WiLabsConfig.DEFAULT_WORKER_THREAD_COUNT, AppRookConfig.defaultConfig().getWorkerThreadCount());
		assertEquals(WiLabsConfig.class, WiLabsConfig.defaultConfig().getClass());
		JsonObject json = new JsonObject("""
				{
				  "contextThreadCount": 2, "workerThreadCount": 3,
				  "wiTelemetryConfig": {"flushBatchSize": 7, "maxPoolSize": 9},
				  "telemetryConfig": {"schemaVersion": 1, "producer": {"flushBatchSize": 3}},
				  "cachePersistenceDirectory": "cache", "cacheJournalMaxBytes": 8192
				}
				""");
		WiLabsConfig legacy = WiLabsConfig.of(json);
		AppRookConfig modern = AppRookConfig.of(json);
		var expected = new JsonObject(Json.encode(legacy)).toMap();
		assertEquals(expected, new JsonObject(Json.encode(modern)).toMap());
		assertEquals(expected, new JsonObject(Json.encode(AppRookConfig.fromLegacy(legacy))).toMap());
		assertEquals(2, modern.getContextThreadCount());
		assertEquals(3, modern.getWorkerThreadCount());
		assertEquals("cache", modern.getCachePersistenceDirectory());
		assertEquals(8192, modern.getCacheJournalMaxBytes());
		assertEquals(3, modern.resolveTelemetryProducer().getFlushBatchSize());
		assertEquals(9, modern.resolveTelemetryProducer().getMaxPoolSize());
		assertThrows(JsonDecodeException.class, () -> AppRookConfig.of(new JsonObject("{\"telemetryConfig\":null}")));
	}

	@Test
	void legacyGetterAndSetterOverridesStillControlTheRuntime() throws Exception {
		WiTelemetryConfig producer = new WiTelemetryConfig();
		WiLabsConfig legacy = new WiLabsConfig() {
			@Override
			public int getContextThreadCount() {
				return 1;
			}

			@Override
			public WiTelemetryConfig resolveTelemetryProducer() {
				return producer;
			}

			@Override
			public void setCacheJournalMaxBytes(long bytes) {
				super.setCacheJournalMaxBytes(bytes * 2);
			}
		};
		legacy.setWorkerThreadCount(1);
		Context context = new Context(legacy) {
			private WiLabsConfig activeConfig;

			@Override
			public WiLabsConfig getWiLabsConfig() {
				return activeConfig;
			}

			@Override
			public void setWiLabsConfig(WiLabsConfig config) {
				activeConfig = config;
			}
		};
		try {
			AppRookConfig view = context.getAppRookConfig();
			assertSame(legacy, context.getWiLabsConfig());
			assertSame(view, context.getAppRookConfig());
			assertSame(view, AppRookConfig.fromLegacy(legacy));
			assertSame(legacy, AppRookConfig.toLegacy(view));
			assertSame(producer, view.resolveTelemetryProducer());
			assertEquals(1, view.getContextThreadCount());
			view.setCacheJournalMaxBytes(4096);
			assertEquals(8192, legacy.getCacheJournalMaxBytes());
			legacy.getCacheSnapshotPolicy().setEnabled(true);
			assertSame(legacy.getCacheSnapshotPolicy(), view.getCacheSnapshotPolicy());
			assertSame(legacy.getCacheAggregateLimits(), view.getCacheAggregateLimits());

			AppRookConfig modern = new AppRookConfig();
			context.setAppRookConfig(modern);
			assertSame(modern, context.getWiLabsConfig());
			assertSame(modern, context.getAppRookConfig());
			context.setAppRookConfig(view);
			assertSame(legacy, context.getWiLabsConfig());
			assertSame(view, context.getAppRookConfig());
			context.setAppRookConfig(null);
			assertNull(context.getWiLabsConfig());
			assertNull(context.getAppRookConfig());
		} finally {
			shutdownGroups(context);
		}
	}

	@Test
	void typedApplicationConstructorUsesTheOriginalConfiguration() throws Exception {
		AppRookConfig modern = AppRookConfig.of(new JsonObject().put("contextThreadCount", 1).put("workerThreadCount", 1));
		EventBusApplication app = new EventBusApplication("modern", modern);
		try {
			assertSame(modern, app.getWiLabsConfig());
			assertSame(modern, app.getAppRookConfig());
		} finally {
			shutdownGroups(app);
		}
		WiLabsConfig legacy = new WiLabsConfig();
		legacy.setContextThreadCount(1);
		legacy.setWorkerThreadCount(1);
		AppRookConfig view = AppRookConfig.fromLegacy(legacy);
		EventBusApplication bridged = new EventBusApplication("legacy", view);
		try {
			assertSame(legacy, bridged.getWiLabsConfig());
			assertSame(view, bridged.getAppRookConfig());
		} finally {
			shutdownGroups(bridged);
		}
	}

	@Test
	void originalSerializedFormAndItsLiveViewRoundTrip() throws Exception {
		byte[] fixture = Base64.getMimeDecoder().decode(LEGACY_STREAM);
		WiLabsConfig legacy = assertInstanceOf(WiLabsConfig.class, deserialize(fixture));
		AppRookConfig view = AppRookConfig.fromLegacy(legacy);
		assertEquals(3, view.getContextThreadCount());
		assertEquals(5, view.getWorkerThreadCount());
		assertEquals(8192, view.getCacheJournalMaxBytes());
		assertEquals("old-cache", view.getCachePersistenceDirectory());
		assertEquals(7, view.getCacheAggregateMaxConcurrent());
		assertEquals(111, view.getCacheAggregateLimits().getMaxScannedEntries());
		assertEquals(222, view.getCacheSnapshotPolicy().getMaxRows());
		assertArrayEquals(fixture, serialize(legacy));

		AppRookConfig modern = AppRookConfig.defaultConfig();
		var restored = (Object[]) deserialize(serialize(new Object[]{legacy, view, modern}));
		WiLabsConfig restoredLegacy = (WiLabsConfig) restored[0];
		AppRookConfig restoredView = (AppRookConfig) restored[1];
		assertSame(restoredLegacy, AppRookConfig.toLegacy(restoredView));
		assertSame(restoredView, AppRookConfig.fromLegacy(restoredLegacy));
		restoredView.setContextThreadCount(4);
		assertEquals(4, restoredLegacy.getContextThreadCount());
		AppRookConfig restoredModern = assertInstanceOf(AppRookConfig.class, restored[2]);
		assertSame(restoredModern, AppRookConfig.toLegacy(restoredModern));
		assertEquals(modern.getContextThreadCount(), restoredModern.getContextThreadCount());
	}

	private static void shutdownGroups(Context context) throws Exception {
		var contextClosed = context.getContextEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
		var workerClosed = context.getWorkerEventLoopGroup().shutdownGracefully(0, 1, SECONDS);
		contextClosed.get(5, SECONDS);
		workerClosed.get(5, SECONDS);
	}

	private static byte[] serialize(Object object) throws Exception {
		var bytes = new ByteArrayOutputStream();
		try (var stream = new ObjectOutputStream(bytes)) {
			stream.writeObject(object);
		}
		return bytes.toByteArray();
	}

	private static Object deserialize(byte[] bytes) throws Exception {
		try (var stream = new ObjectInputStream(new ByteArrayInputStream(bytes))) {
			return stream.readObject();
		}
	}
}
