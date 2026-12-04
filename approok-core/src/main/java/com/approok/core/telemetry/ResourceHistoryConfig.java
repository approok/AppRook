package com.approok.core.telemetry;

import java.io.Serializable;
import java.nio.file.Path;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Independent resource history settings shared by the samplers and Management.
 *
 * @param enabled whether this feature is enabled
 * @param directory the path where history is stored, or {@code null} for the default
 * @param pollIntervalMs the polling interval in milliseconds
 * @param maxPendingSamples the maximum number of samples waiting to be collected
 * @param maxDiskBytes the storage budget in bytes
 * @param maxSeries the maximum number of tracked time series
 * @param maxQueryBuckets the maximum number of buckets a query can request
 * @param tiers the aggregation and retention rules for history
 * @param gc the garbage-collection history settings or snapshot
 * @param tcpListenerDetails the settings for detailed TCP listener history
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResourceHistoryConfig(boolean enabled, String directory, int pollIntervalMs, int maxPendingSamples,
		long maxDiskBytes, int maxSeries, int maxQueryBuckets, List<Tier> tiers, Gc gc, TcpListenerDetails tcpListenerDetails) implements Serializable {
	public static final int DEFAULT_POLL_MS = 5000;
	public static final int DEFAULT_PENDING = 60;
	public static final long DEFAULT_DISK_BYTES = 64L * 1024 * 1024;
	public static final int DEFAULT_SERIES = 448;
	public static final int DEFAULT_QUERY_BUCKETS = 300;
	public static final List<Tier> DEFAULT_TIERS = List.of(new Tier(60, 172800), new Tier(900, 2592000), new Tier(3600, 15552000));
	/**
	 * Configures resource history without JVM pause or detailed TCP listener collection.
	 *
	 * @param enabled whether this feature is enabled
	 * @param directory the path where history is stored, or {@code null} for the default
	 * @param pollIntervalMs the polling interval in milliseconds
	 * @param maxPendingSamples the maximum number of samples waiting to be collected
	 * @param maxDiskBytes the storage budget in bytes
	 * @param maxSeries the maximum number of tracked time series
	 * @param maxQueryBuckets the maximum number of buckets a query can request
	 * @param tiers the aggregation and retention rules for history
	 */
	public ResourceHistoryConfig(boolean enabled, String directory, int pollIntervalMs, int maxPendingSamples,
			long maxDiskBytes, int maxSeries, int maxQueryBuckets, List<Tier> tiers) {
		this(enabled, directory, pollIntervalMs, maxPendingSamples, maxDiskBytes, maxSeries, maxQueryBuckets, tiers, Gc.DEFAULT, null);
	}

	/**
	 * Configures resource history and optional JVM pauses without detailed TCP listener collection.
	 *
	 * @param enabled whether this feature is enabled
	 * @param directory the path where history is stored, or {@code null} for the default
	 * @param pollIntervalMs the polling interval in milliseconds
	 * @param maxPendingSamples the maximum number of samples waiting to be collected
	 * @param maxDiskBytes the storage budget in bytes
	 * @param maxSeries the maximum number of tracked time series
	 * @param maxQueryBuckets the maximum number of buckets a query can request
	 * @param tiers the aggregation and retention rules for history
	 * @param gc the garbage-collection history settings or snapshot
	 */
	public ResourceHistoryConfig(boolean enabled, String directory, int pollIntervalMs, int maxPendingSamples,
			long maxDiskBytes, int maxSeries, int maxQueryBuckets, List<Tier> tiers, Gc gc) {
		this(enabled, directory, pollIntervalMs, maxPendingSamples, maxDiskBytes, maxSeries, maxQueryBuckets, tiers, gc, null);
	}

	/**
	 * Validates storage and copies the retention tiers. Tiers must have increasingly coarse
	 * resolutions that are exact multiples of the preceding tier.
	 *
	 * @param enabled whether this feature is enabled
	 * @param directory the path where history is stored, or {@code null} for the default
	 * @param pollIntervalMs the polling interval in milliseconds
	 * @param maxPendingSamples the maximum number of samples waiting to be collected
	 * @param maxDiskBytes the storage budget in bytes
	 * @param maxSeries the maximum number of tracked time series
	 * @param maxQueryBuckets the maximum number of buckets a query can request
	 * @param tiers the aggregation and retention rules for history
	 * @param gc the garbage-collection history settings or snapshot
	 * @param tcpListenerDetails the settings for detailed TCP listener history
	 * @throws IllegalArgumentException if a setting is invalid or tiers are out of order
	 */
	public ResourceHistoryConfig {
		if (gc == null) gc = Gc.DEFAULT;
		if (gc.enabled() && !enabled) throw invalid("gc.enabled requires resource history to be enabled");
		if (tcpListenerDetails != null && tcpListenerDetails.enabled() && !enabled)
			throw invalid("tcpListenerDetails.enabled requires resource history to be enabled");
		if (directory != null && directory.isBlank()) throw invalid("directory must not be blank");
		if (directory != null) {
			try { Path.of(directory); }
			catch (IllegalArgumentException invalid) { throw invalid("directory is invalid"); }
		}
		bounds("pollIntervalMs", pollIntervalMs, 500, 60000);
		bounds("maxPendingSamples", maxPendingSamples, 2, 256);
		bounds("maxDiskBytes", maxDiskBytes, 65536, 256L * 1024 * 1024);
		bounds("maxSeries", maxSeries, 1, 4096);
		bounds("maxQueryBuckets", maxQueryBuckets, 1, 1200);
		tiers = List.copyOf(tiers);
		if (tiers.isEmpty() || tiers.size() > 3) throw invalid("tiers must contain one to three layers");
		for (int i = 1; i < tiers.size(); i++) {
			Tier previous = tiers.get(i - 1);
			Tier current = tiers.get(i);
			if (current.resolutionSeconds() <= previous.resolutionSeconds() || current.resolutionSeconds() % previous.resolutionSeconds() != 0
					|| current.retentionSeconds() < previous.retentionSeconds()) throw invalid("tiers require increasing divisible resolutions and retention");
		}
	}

	/**
	 * Sets separate storage and series limits for detailed TCP listener history.
	 *
	 * @param enabled whether this feature is enabled
	 * @param maxDiskBytes the storage budget in bytes
	 * @param maxSeries the maximum number of tracked time series
	 */
	public record TcpListenerDetails(boolean enabled, long maxDiskBytes, int maxSeries) implements Serializable {
		public static final long DEFAULT_DISK_BYTES = 16L * 1024 * 1024;
		public static final int DEFAULT_MAX_SERIES = 256;

		/**
		 * Sets the TCP listener history budgets.
		 *
		 * @param enabled whether this feature is enabled
		 * @param maxDiskBytes the storage budget in bytes
		 * @param maxSeries the maximum number of tracked time series
		 * @throws IllegalArgumentException if the byte or series limit is out of range
		 */
		public TcpListenerDetails {
			bounds("tcpListenerDetails.maxDiskBytes", maxDiskBytes, 65_536, 256L * 1024 * 1024);
			bounds("tcpListenerDetails.maxSeries", maxSeries, 1, 4096);
		}
	}

	/**
	 * Controls node-local JVM pause collection and bounds the pending slices and JFR storage.
	 *
	 * @param enabled whether this feature is enabled
	 * @param maxPendingSlices the maximum number of JVM pause slices waiting to be polled
	 * @param maxRecordingBytes the byte budget for the JFR recording
	 */
	public record Gc(boolean enabled, int maxPendingSlices, long maxRecordingBytes) implements Serializable {
		public static final Gc DEFAULT = new Gc(false, 120, 8L * 1024 * 1024);
		/**
		 * Sets the limits for pending JVM pause slices and their JFR recording.
		 *
		 * @param enabled whether this feature is enabled
		 * @param maxPendingSlices the maximum number of JVM pause slices waiting to be polled
		 * @param maxRecordingBytes the byte budget for the JFR recording
		 * @throws IllegalArgumentException if either limit is out of range
		 */
		public Gc {
			bounds("gc.maxPendingSlices", maxPendingSlices, 2, 256);
			bounds("gc.maxRecordingBytes", maxRecordingBytes, 1024 * 1024, 64L * 1024 * 1024);
		}
	}

	/**
	 * Sets the bucket resolution and retention for one resource history tier.
	 *
	 * @param resolutionSeconds the bucket width in seconds
	 * @param retentionSeconds how long to keep buckets, in seconds
	 */
	public record Tier(int resolutionSeconds, int retentionSeconds) implements Serializable {
		/**
		 * Sets retention for one aggregation tier.
		 *
		 * @param resolutionSeconds the bucket width in seconds
		 * @param retentionSeconds how long to keep buckets, in seconds
		 * @throws IllegalArgumentException if resolution is invalid or retention is shorter than one
		 *     bucket or longer than a year
		 */
		public Tier {
			bounds("tiers.resolutionSeconds", resolutionSeconds, 1, 86400);
			bounds("tiers.retentionSeconds", retentionSeconds, resolutionSeconds, 31_536_000);
		}
		/**
		 * {@return the bucket width in milliseconds}
		 */
		public long widthMs() { return resolutionSeconds * 1000L; }
	}

	private static void bounds(String field, long value, long min, long max) {
		if (value < min || value > max) throw invalid(field + " must be between " + min + " and " + max);
	}

	private static IllegalArgumentException invalid(String reason) {
		return new IllegalArgumentException("telemetryConfig.resourceHistory." + reason);
	}
}
