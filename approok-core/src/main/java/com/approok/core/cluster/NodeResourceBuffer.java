package com.approok.core.cluster;

import java.util.ArrayDeque;
import java.util.List;
import java.util.function.Consumer;

import com.approok.core.telemetry.TelemetryConfig;

/**
 * Keeps a short history of a node's JVM and host resource readings so a
 * poller can fetch them between samples. Read the history with
 * {@link #report(String, long)}. When the buffer fills up, each new
 * reading replaces the oldest one.
 */
public final class NodeResourceBuffer implements Consumer<NodeResourceSample>, AutoCloseable {
	/**
	 * Byte limit for a node resource history response.
	 */
	public static final int MAX_REPORT_BYTES = 128 * 1024;
	private final Settings settings;
	private final int capacity;
	private final ArrayDeque<Reading> pending = new ArrayDeque<>();
	private long sequence;
	private volatile boolean closed;

	/**
	 * Sets up the buffer using the resource sampling and history settings.
	 * The buffer stays empty when history is off or both sources are disabled.
	 *
	 * @param config the telemetry settings, or {@code null} to disable buffering
	 */
	public NodeResourceBuffer(TelemetryConfig config) {
		var resources = config == null ? null : config.nodeResources();
		var history = config == null ? null : config.resourceHistory();
		boolean jvm = resources != null && resources.jvmEnabled();
		boolean environment = resources != null && resources.environmentEnabled();
		boolean enabled = history != null && history.enabled();
		settings = new Settings(enabled, jvm, environment, resources == null ? null : resources.sampleIntervalMs());
		capacity = enabled && (jvm || environment) ? history.maxPendingSamples() : 0;
	}

	/**
	 * Stores a sample when buffering is on and at least one resource reading is
	 * present. Drops the oldest reading first if the buffer is full.
	 *
	 * @param sample the non-null sample from the node resource sampler
	 */
	@Override public synchronized void accept(NodeResourceSample sample) {
		if (closed || capacity == 0) return;
		var jvm = sample.jvm();
		var environment = sample.environment();
		if ((jvm == null || jvm.cpuPercent() == null && jvm.heapUsedBytes() == null && jvm.heapCommittedBytes() == null && jvm.heapMaxBytes() == null)
				&& (environment == null || environment.cpuPercent() == null && environment.ramUsedBytes() == null && environment.ramTotalBytes() == null)) return;
		if (pending.size() == capacity) pending.removeFirst();
		pending.addLast(new Reading(++sequence, sample));
	}

	/** Seals this deployment's history. A queued delivery checks the flag after it acquires the buffer. */
	@Override public void close() { closed = true; }

	/**
	 * Returns the retained readings that came after the given sequence number.
	 * Pass {@code 0} on the first call, then pass the previous report's
	 * {@code lastSequence()} to pick up where you left off.
	 *
	 * @param nodeId the node identifier to include in the report
	 * @param after the last sequence number the caller has seen, exclusive
	 * @return a report with an empty readings list if no retained reading matches
	 */
	public synchronized Report report(String nodeId, long after) {
		return report(nodeId, after, null);
	}

	/**
	 * Returns the same resource snapshot as {@link #report(String, long)}
	 * and attaches the supplied garbage-collection snapshot.
	 *
	 * @param nodeId the node identifier to include in the report
	 * @param after the last resource sequence number the caller has seen, exclusive
	 * @param gc the independently collected pause history, or {@code null} to omit it
	 * @return the retained readings and optional pause history
	 */
	public synchronized Report report(String nodeId, long after, NodeGcHistory.Report gc) {
		long earliest = pending.isEmpty() ? 0 : pending.getFirst().sequence();
		return new Report(nodeId, settings, earliest, sequence, pending.stream().filter(reading -> reading.sequence() > after).toList(), gc);
	}

	/**
	 * Gets the cluster topic used to request one node's resource history.
	 *
	 * @param nodeId the target node identifier
	 * @return the topic for this node's resource history
	 */
	public static String topic(String nodeId) { return nodeId + "-node-resource-history"; }
	/**
	 * Shows which resource readings the node is configured to collect.
	 *
	 * @param enabled whether resource history is enabled
	 * @param jvmEnabled whether JVM readings are enabled
	 * @param environmentEnabled whether host readings are enabled
	 * @param sampleIntervalMs the sampling interval in milliseconds, or {@code null} when absent
	 */
	public record Settings(boolean enabled, boolean jvmEnabled, boolean environmentEnabled, Integer sampleIntervalMs) {}
	/**
	 * Pairs a node resource sample with a sequence number so callers can fetch
	 * only the samples they have yet to read.
	 *
	 * @param sequence the node-local sequence number, starting at one
	 * @param sample the resource readings recorded for that sequence
	 */
	public record Reading(long sequence, NodeResourceSample sample) {}
	/**
	 * A snapshot of the node's retained resource history. Compare a caller's
	 * cursor with {@code firstSequence} to tell when older readings have rolled
	 * out of the buffer.
	 *
	 * @param nodeId the node that supplied the snapshot
	 * @param settings the node's resource collection settings
	 * @param firstSequence the oldest retained sequence, or zero for an empty buffer
	 * @param lastSequence the most recent sequence assigned by the buffer
	 * @param readings the retained readings after the requested cursor, oldest first
	 * @param gc the attached garbage-collection history, or {@code null} when omitted
	 */
	public record Report(String nodeId, Settings settings, long firstSequence, long lastSequence, List<Reading> readings,
			@com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) NodeGcHistory.Report gc) {
		/**
		 * Creates a resource report without a garbage-collection snapshot.
		 *
		 * @param nodeId the node that supplied the readings
		 * @param settings the node's resource collection settings
		 * @param firstSequence the oldest retained sequence, or zero for an empty buffer
		 * @param lastSequence the most recent sequence assigned by the buffer
		 * @param readings the readings included in this report
		 */
		public Report(String nodeId, Settings settings, long firstSequence, long lastSequence, List<Reading> readings) {
			this(nodeId, settings, firstSequence, lastSequence, readings, null);
		}
	}
}
