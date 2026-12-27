package com.approok.core.telemetry;

import java.util.List;

import com.approok.core.buffer.Buffer;

/** Uses the {@link WiTelemetryJson} codec for both legacy and AppRook telemetry. */
public final class AppRookTelemetryJson {

	private AppRookTelemetryJson() {
	}

	/**
	 * Encodes a batch for EventBus delivery.
	 * @param batch samples to send
	 * @return UTF-8 JSON buffer owned by the caller
	 */
	public static Buffer encodeBatch(WiTelemetryBatch batch) {
		return WiTelemetryJson.encodeBatch(batch);
	}

	/**
	 * Measures one sample without array or batch framing.
	 * @param message sample to measure
	 * @return size of the JSON record in UTF-8 bytes
	 */
	public static int recordSizeBytes(WiTelemetryMessage message) {
		return WiTelemetryJson.recordSizeBytes(message);
	}

	/**
	 * Reads a batch using the existing message and payload formats.
	 * @param body encoded batch, retained by the caller
	 * @return the decoded batch
	 */
	public static AppRookTelemetryBatch decodeBatch(Buffer body) {
		return WiTelemetryJson.decodeBatch(body, AppRookTelemetryBatch.class);
	}

	/**
	 * Encodes records in the order supplied.
	 * @param messages samples to encode
	 * @return a JSON array of samples
	 */
	public static String encodeMessages(List<? extends WiTelemetryMessage> messages) {
		return WiTelemetryJson.encodeMessageList(messages);
	}
}
