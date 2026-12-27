package com.approok.management;

import com.approok.core.app.WiApplication;

/**
 * AppRook name for {@link WiTelemetryCollectorService}. Both names use the same
 * cache and ingest topic. Initialize only one collector per application.
 */
public class AppRookTelemetryCollectorService extends WiTelemetryCollectorService {

	/**
	 * Creates a collector using the application's telemetry settings.
	 * @param app owner of the cache and EventBus
	 */
	public AppRookTelemetryCollectorService(WiApplication app) {
		super(app);
	}

	AppRookTelemetryCollectorService(WiApplication app, ManagementConfig config) {
		super(app, config);
	}
}
