package com.approok.core.telemetry;

import java.util.List;

/**
 * Batch for the existing telemetry JSON format. Its message list accepts both
 * {@link WiTelemetryMessage} and {@link AppRookTelemetryMessage} instances.
 */
public class AppRookTelemetryBatch extends WiTelemetryBatch {

	private static final long serialVersionUID = 1L;

	/** Creates an empty batch. */
	public AppRookTelemetryBatch() {
	}

	@Override
	public AppRookTelemetryBatch setBatchId(String batchId) {
		super.setBatchId(batchId);
		return this;
	}

	@Override
	public AppRookTelemetryBatch setSourceNodeId(String sourceNodeId) {
		super.setSourceNodeId(sourceNodeId);
		return this;
	}

	@Override
	public AppRookTelemetryBatch setCreatedAt(long createdAt) {
		super.setCreatedAt(createdAt);
		return this;
	}

	@Override
	public AppRookTelemetryBatch setMessages(List<WiTelemetryMessage> messages) {
		super.setMessages(messages);
		return this;
	}
}
