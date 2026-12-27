package com.approok.app;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Handler;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.AppRookTelemetryType;
import com.approok.core.telemetry.WiTelemetryType;

class TelemetryApplicationConfigTest {
	@Test
	void applicationInitializerLoadsRootTelemetryAndLegacyOverrides() throws Exception {
		var config = new JsonObject("""
				{
				  "name": "telemetry-config-test", "type": "EventBusApp",
				  "eventBusConfig": {},
				  "appRookConfig": {"contextThreadCount": 1, "workerThreadCount": 1},
				  "wiTelemetryConfig": {"flushBatchSize": 7, "maxPoolSize": 30},
				  "telemetryConfig": {
				    "schemaVersion": 1,
				    "producer": {"flushBatchSize": 3, "enabledTypes": ["HTTP"]},
				    "events": {"maxBytes": 4096}
				  }
				}
				""");
		var wrapper = new AbstractApplication() {
			@Override public void built(WiApplication app) {}
			@Override public void deployed(WiApplication app) {}
			@Override public void stop(Handler<AsyncResult<Void>> handler) {}
			@Override public void onBuildException(Throwable error) { throw new AssertionError(error); }
		};
		var initializer = new ApplicationInitializer(new String[0], wrapper);
		initializer.setConfig(config);
		wrapper.setConfig(config);
		try {
			initializer.build();
			var app = wrapper.getApplication();
			assertNotNull(app);
			var runtime = app.getAppRookConfig();
			var producer = runtime.resolveTelemetryProducer();
			assertEquals(3, producer.getFlushBatchSize());
			assertEquals(30, producer.getMaxPoolSize());
			assertEquals(Set.of(AppRookTelemetryType.HTTP), producer.getEnabledTypes());
			assertSame(WiTelemetryType.HTTP, producer.getEnabledTypes().iterator().next());
			assertEquals(4096L, runtime.getTelemetryConfig().events().maxBytes());
		} finally {
			var app = wrapper.getApplication();
			if (app != null) {
				app.getContextEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
				app.getWorkerEventLoopGroup().shutdownGracefully(0, 1, TimeUnit.SECONDS).syncUninterruptibly();
			}
		}
	}
}
