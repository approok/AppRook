package com.approok.core.telemetry;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Transport envelope containing telemetry messages drained from one node in a flush.
 * Inspect the batch ID and source node for correlation, then process its messages.
 */
public class WiTelemetryBatch implements Serializable {

	private static final long serialVersionUID = 1L;

	/** Batch ID. */
	private String batchId;
	/** Source node ID. */
	private String sourceNodeId;
	/** Created at. */
	private long createdAt;
	/** Messages. */
	private List<WiTelemetryMessage> messages = new ArrayList<>();

	/** Creates a telemetry batch with default field values. */
	public WiTelemetryBatch() {
	}

	/** {@return the batch ID} */
	public String getBatchId() {
		return batchId;
	}

	/**
	 * Sets the batch ID.
	 *
	 * @param batchId new batch ID
	 * @return this telemetry batch
	 */
	public WiTelemetryBatch setBatchId(String batchId) {
		this.batchId = batchId;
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
	 * @return this telemetry batch
	 */
	public WiTelemetryBatch setSourceNodeId(String sourceNodeId) {
		this.sourceNodeId = sourceNodeId;
		return this;
	}

	/** {@return the batch creation time in Unix epoch milliseconds} */
	public long getCreatedAt() {
		return createdAt;
	}

	/**
	 * Records the time the batch was assembled.
	 * @param createdAt Unix epoch milliseconds
	 * @return this batch
	 */
	public WiTelemetryBatch setCreatedAt(long createdAt) {
		this.createdAt = createdAt;
		return this;
	}

	/** {@return the backing list of messages in this batch} */
	public List<WiTelemetryMessage> getMessages() {
		return messages;
	}

	/**
	 * Stores the supplied list by reference. Passing null creates an empty mutable list.
	 * @param messages drained telemetry samples, possibly null
	 * @return this batch
	 */
	public WiTelemetryBatch setMessages(List<WiTelemetryMessage> messages) {
		this.messages = messages != null ? messages : new ArrayList<>();
		return this;
	}
}
