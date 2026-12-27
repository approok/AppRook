package com.approok.management;

import com.approok.core.app.WiApplication;
import com.approok.core.async.AsyncResult;
import com.approok.core.async.Future;
import com.approok.core.async.Handler;

/** Initializes telemetry collection after the management application starts. */
public class ManagementService {

	private final WiApplication parentApp;
	private final ManagementConfig config;
	private AppRookTelemetryCollectorService telemetryCollector;

	/**
	 * Stores the parent application and its management configuration.
	 * @param parentApp application that owns telemetry
	 * @param config settings, or null to skip initialization
	 */
	public ManagementService(WiApplication parentApp, ManagementConfig config) {
		this.parentApp = parentApp;
		this.config = config;
	}

	/**
	 * Initializes telemetry when a parent application and configuration are available.
	 * @param handler receives initialization outcome
	 */
	public void init(Handler<AsyncResult<Void>> handler) {
		if (config == null || parentApp == null) {
			handler.handle(Future.succeededFuture());
			return;
		}
		telemetryCollector = new AppRookTelemetryCollectorService(parentApp, config);
		telemetryCollector.init(handler);
	}

	void stop() {
		if (telemetryCollector != null) {
			telemetryCollector.stop();
		}
	}

	/** {@return the telemetry collector} */
	public WiTelemetryCollectorService getTelemetryCollector() {
		return telemetryCollector;
	}
}
