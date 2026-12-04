package com.approok.core.telemetry;

import java.io.Serializable;
import java.util.Set;

/**
 * Configures a node's telemetry queue and collector. Set values before starting the
 * pool. The pool reads capacity and batch size during use and fixes its flush interval
 * when scheduled.
 */
public class WiTelemetryConfig implements Serializable {

	/** Creates a telemetry configuration with its default settings. */
	public WiTelemetryConfig() {
	}

	private static final long serialVersionUID = 1L;

	/** Maximum pool size. */
	private int maxPoolSize = 10_000;
	/** Flush batch size. */
	private int flushBatchSize = 500;
	/** Flush interval in milliseconds. */
	private long flushIntervalMs = 1000;
	/**
	 * The byte limit for a single encoded telemetry batch.
	 */
	private Long maxBatchBytes;
	/**
	 * The byte limit for queued encoded records.
	 */
	private Long maxPendingBytes;
	/**
	 * The telemetry record types permitted for publication.
	 */
	private Set<WiTelemetryType> enabledTypes;

	/**
	 * EventBus address/topic to publish batches to.
	 */
	private String collectorAddress = WiTelemetryTopics.TELEMETRY_INGEST;

	/** {@return the maximum pool size} */
	public int getMaxPoolSize() {
		return maxPoolSize;
	}

	/**
	 * Sets the queue admission threshold. New samples can be dropped when the queue reaches this limit.
	 * @param maxPoolSize maximum queued messages
	 * @return this configuration
	 */
	public WiTelemetryConfig setMaxPoolSize(int maxPoolSize) {
		this.maxPoolSize = maxPoolSize;
		return this;
	}

	/** {@return the flush batch size} */
	public int getFlushBatchSize() {
		return flushBatchSize;
	}

	/**
	 * Sets how many messages the pool will drain per flush. The pool drains at least one when work is available.
	 * @param flushBatchSize requested batch size in messages
	 * @return this configuration
	 */
	public WiTelemetryConfig setFlushBatchSize(int flushBatchSize) {
		this.flushBatchSize = flushBatchSize;
		return this;
	}

	/** {@return the requested flush interval in milliseconds} */
	public long getFlushIntervalMs() {
		return flushIntervalMs;
	}

	/**
	 * Sets the interval read when periodic flushing starts. The pool uses at least 100 milliseconds.
	 * @param flushIntervalMs requested milliseconds between flushes
	 * @return this configuration
	 */
	public WiTelemetryConfig setFlushIntervalMs(long flushIntervalMs) {
		this.flushIntervalMs = flushIntervalMs;
		return this;
	}

	/** {@return the collector address} */
	public String getCollectorAddress() {
		return collectorAddress;
	}

	/**
	 * Sets the event bus topic used for telemetry batches.
	 * @param collectorAddress consumer topic
	 * @return this configuration
	 */
	public WiTelemetryConfig setCollectorAddress(String collectorAddress) {
		this.collectorAddress = collectorAddress;
		return this;
	}

	/** {@return the encoded UTF-8 batch limit, or {@link Long#MAX_VALUE} when unset} */
	public long getMaxBatchBytes() {
		return maxBatchBytes == null ? Long.MAX_VALUE : maxBatchBytes;
	}

	/**
	 * Sets the encoded UTF-8 byte budget per batch before the producer starts.
	 *
	 * @param maxBatchBytes the maximum encoded size of one batch in bytes
	 * @return this producer configuration
	 */
	public WiTelemetryConfig setMaxBatchBytes(long maxBatchBytes) {
		this.maxBatchBytes = maxBatchBytes;
		return this;
	}

	/** {@return the pending UTF-8 record byte limit, or {@link Long#MAX_VALUE} when unset} */
	public long getMaxPendingBytes() {
		return maxPendingBytes == null ? Long.MAX_VALUE : maxPendingBytes;
	}

	/**
	 * Sets the sum of encoded UTF-8 record bytes allowed in the producer queue.
	 *
	 * @param maxPendingBytes the byte limit for queued records
	 * @return this producer configuration
	 */
	public WiTelemetryConfig setMaxPendingBytes(long maxPendingBytes) {
		this.maxPendingBytes = maxPendingBytes;
		return this;
	}

	/** {@return the allowed telemetry types, or null to keep all types enabled} */
	public Set<WiTelemetryType> getEnabledTypes() {
		return enabledTypes;
	}

	/**
	 * Sets the allowed telemetry types. An empty set disables publishing all types.
	 *
	 * @param enabledTypes the types of telemetry that the producer may publish
	 * @return this producer configuration
	 */
	public WiTelemetryConfig setEnabledTypes(Set<WiTelemetryType> enabledTypes) {
		this.enabledTypes = enabledTypes == null ? null : Set.copyOf(enabledTypes);
		return this;
	}

	/**
	 * {@return whether the configured producer accepts this telemetry type}
	 *
	 * @param type the Java class or configured category
	 */
	public boolean allows(WiTelemetryType type) {
		return enabledTypes == null || (type != null && enabledTypes.contains(type));
	}

	/**
	 * Validates effective limits before starting a configured producer.
	 *
	 * @return this configuration after validation
	 */
	public WiTelemetryConfig validate() {
		if (maxPoolSize <= 0) throw invalid("maxPoolSize");
		if (flushBatchSize <= 0) throw invalid("flushBatchSize");
		if (flushIntervalMs <= 0) throw invalid("flushIntervalMs");
		if (getMaxBatchBytes() <= 0) throw invalid("maxBatchBytes");
		if (getMaxPendingBytes() <= 0) throw invalid("maxPendingBytes");
		if (collectorAddress == null || collectorAddress.isBlank()) {
			throw new IllegalArgumentException("Telemetry producer collectorAddress must not be blank");
		}
		return this;
	}

	private static IllegalArgumentException invalid(String field) {
		return new IllegalArgumentException("Telemetry producer " + field + " must be positive");
	}
}
