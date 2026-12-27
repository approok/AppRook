package com.approok.core.telemetry;

import com.approok.core.json.JsonObject;

/**
 * A telemetry sample with the same fields and payload ownership as {@link WiTelemetryMessage}.
 */
public class AppRookTelemetryMessage extends WiTelemetryMessage {

	private static final long serialVersionUID = 1L;

	/** Creates an empty sample. */
	public AppRookTelemetryMessage() {
	}

	@Override
	public AppRookTelemetryMessage setId(String id) {
		super.setId(id);
		return this;
	}

	@Override
	public AppRookTelemetryMessage setType(WiTelemetryType type) {
		super.setType(type);
		return this;
	}

	@Override
	public AppRookTelemetryMessage setSourceNodeId(String sourceNodeId) {
		super.setSourceNodeId(sourceNodeId);
		return this;
	}

	@Override
	public AppRookTelemetryMessage setSourceNodeName(String sourceNodeName) {
		super.setSourceNodeName(sourceNodeName);
		return this;
	}

	@Override
	public AppRookTelemetryMessage setTimestamp(long timestamp) {
		super.setTimestamp(timestamp);
		return this;
	}

	@Override
	public AppRookTelemetryMessage setSeq(long seq) {
		super.setSeq(seq);
		return this;
	}

	@Override
	public AppRookTelemetryMessage setPayload(JsonObject payload) {
		super.setPayload(payload);
		return this;
	}
}
