package com.approok.core.telemetry;

import java.io.Serializable;

import com.approok.core.json.JsonObject;

/**
 * Serializable sample carrying its source, type, observation time and payload. The
 * producing pool assigns a sequence within that pool for correlation.
 */
public class WiTelemetryMessage implements Serializable {

	private static final long serialVersionUID = 1L;

	/** Identifier. */
	private String id;
	/** Type. */
	private WiTelemetryType type;
	/** Source node ID. */
	private String sourceNodeId;
	/** Source node name. */
	private String sourceNodeName;
	/** Timestamp. */
	private long timestamp;
	/** Seq. */
	private long seq;

	/**
	 * Domain-specific payload.
	 */
	private JsonObject payload;

	/** Creates a telemetry message with default field values. */
	public WiTelemetryMessage() {
	}

	/** {@return the identifier} */
	public String getId() {
		return id;
	}

	/**
	 * Sets the identifier.
	 *
	 * @param id identifier
	 * @return this telemetry message
	 */
	public WiTelemetryMessage setId(String id) {
		this.id = id;
		return this;
	}

	/** {@return the type} */
	public WiTelemetryType getType() {
		return type;
	}

	/**
	 * Sets the type.
	 *
	 * @param type new type
	 * @return this telemetry message
	 */
	public WiTelemetryMessage setType(WiTelemetryType type) {
		this.type = type;
		return this;
	}

	/** {@return the source node ID} */
	public String getSourceNodeId() {
		return sourceNodeId;
	}

	/**
	 * Sets the source node ID.
	 *
	 * @param sourceNodeId new source node ID
	 * @return this telemetry message
	 */
	public WiTelemetryMessage setSourceNodeId(String sourceNodeId) {
		this.sourceNodeId = sourceNodeId;
		return this;
	}

	/** {@return the source node name} */
	public String getSourceNodeName() {
		return sourceNodeName;
	}

	/**
	 * Sets the source node name.
	 *
	 * @param sourceNodeName new source node name
	 * @return this telemetry message
	 */
	public WiTelemetryMessage setSourceNodeName(String sourceNodeName) {
		this.sourceNodeName = sourceNodeName;
		return this;
	}

	/** {@return the publish timestamp in Unix epoch milliseconds} */
	public long getTimestamp() {
		return timestamp;
	}

	/**
	 * Sets the observation time.
	 * @param timestamp Unix epoch milliseconds
	 * @return this sample
	 */
	public WiTelemetryMessage setTimestamp(long timestamp) {
		this.timestamp = timestamp;
		return this;
	}

	/** {@return the sequence in the producing pool} */
	public long getSeq() {
		return seq;
	}

	/**
	 * Sets the seq.
	 *
	 * @param seq new seq
	 * @return this telemetry message
	 */
	public WiTelemetryMessage setSeq(long seq) {
		this.seq = seq;
		return this;
	}

	/** {@return the sample data by reference, or null if unset} */
	public JsonObject getPayload() {
		return payload;
	}

	/**
	 * Stores the sample data by reference.
	 * @param payload domain-specific fields, possibly null
	 * @return this sample
	 */
	public WiTelemetryMessage setPayload(JsonObject payload) {
		this.payload = payload;
		return this;
	}
}
