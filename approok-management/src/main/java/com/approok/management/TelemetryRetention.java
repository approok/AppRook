package com.approok.management;

import com.approok.core.app.AppRookConfig;

/** Effective event cache limits shared by ingestion, cleanup and queries. */
record TelemetryRetention(long retentionMs, int maxRecords, long maxBytes) {
	static TelemetryRetention resolve(AppRookConfig runtime, ManagementConfig legacy) {
		var config = runtime == null ? null : runtime.getTelemetryConfig();
		var events = config == null ? null : config.events();
		return new TelemetryRetention(
				events == null || events.retentionMs() == null ? legacy.getTelemetryRetentionMs() : events.retentionMs(),
				events == null || events.maxRecords() == null ? legacy.getTelemetryMaxRecords() : events.maxRecords(),
				events == null || events.maxBytes() == null ? Long.MAX_VALUE : events.maxBytes());
	}

	boolean hasByteLimit() {
		return maxBytes != Long.MAX_VALUE;
	}

	long cutoff() {
		return System.currentTimeMillis() - retentionMs;
	}
}
