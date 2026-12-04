package com.approok.core.telemetry;

import java.io.Serializable;
import java.nio.file.Path;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Configuration for optional, disk-backed traffic trends. Durations are UTC bucket widths and ages
 * in seconds.
 *
 * @param enabled whether this feature is enabled
 * @param directory the path where history is stored, or {@code null} for the default
 * @param maxDiskBytes the storage budget in bytes
 * @param allowedLatenessSeconds the maximum accepted delay in seconds
 * @param pollIntervalMs the polling interval in milliseconds
 * @param maxQueryBuckets the maximum number of buckets a query can request
 * @param tiers the aggregation and retention rules for history
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record TrendConfig(boolean enabled, String directory, long maxDiskBytes, int allowedLatenessSeconds,
		int pollIntervalMs, int maxQueryBuckets, List<Tier> tiers) implements Serializable {
	public static final long DEFAULT_DISK_BYTES = 1024L * 1024 * 1024;
	public static final int DEFAULT_LATENESS_SECONDS = 900;
	public static final int DEFAULT_POLL_MS = 2_000;
	public static final int DEFAULT_QUERY_BUCKETS = 600;
	public static final List<Tier> DEFAULT_TIERS = List.of(new Tier(60, 172_800, 256L * 1024 * 1024),
			new Tier(900, 2_592_000, 256L * 1024 * 1024), new Tier(3600, 15_552_000, 384L * 1024 * 1024));

	/** Validates the policy before a runtime joins the cluster or opens its store. */
	public TrendConfig {
		if (enabled && (directory == null || directory.isBlank())) invalid("directory is required when enabled");
		if (directory != null) {
			if (directory.isBlank()) invalid("directory must not be blank");
			try { Path.of(directory); } catch (IllegalArgumentException failure) { invalid("directory is invalid"); }
		}
		if (maxDiskBytes < 16_384) invalid("maxDiskBytes must be at least 16384");
		if (pollIntervalMs < 250 || pollIntervalMs > 60_000) invalid("pollIntervalMs must be between 250 and 60000");
		if (maxQueryBuckets < 1 || maxQueryBuckets > 2000) invalid("maxQueryBuckets must be between 1 and 2000");
		tiers = List.copyOf(tiers);
		if (tiers.size() != 3) invalid("tiers must contain three increasing resolutions");
		for (int i = 1; i < tiers.size(); i++) {
			var previous = tiers.get(i - 1);
			var current = tiers.get(i);
			if (current.resolutionSeconds() <= previous.resolutionSeconds()
					|| current.resolutionSeconds() % previous.resolutionSeconds() != 0
					|| current.retentionSeconds() < previous.retentionSeconds()) {
				invalid("tiers must have divisible increasing resolutions and non-decreasing retention");
			}
		}
		if (allowedLatenessSeconds < 1 || 1000L * allowedLatenessSeconds < pollIntervalMs
				|| allowedLatenessSeconds > 120L * tiers.getFirst().resolutionSeconds()) {
			invalid("allowedLatenessSeconds must cover at least one poll and at most 120 fine buckets");
		}
	}

	private static void invalid(String detail) { throw new IllegalArgumentException("telemetryConfig.trends." + detail); }

	/**
	 * Limits the age and storage size of traffic trend buckets at one resolution.
	 *
	 * @param resolutionSeconds the bucket width in seconds
	 * @param retentionSeconds how long to keep buckets, in seconds
	 * @param maxBytes the size limit in bytes
	 */
	public record Tier(int resolutionSeconds, long retentionSeconds, long maxBytes) implements Serializable {
		/**
		 * Sets the bucket width, retention, and storage limit for a traffic trend tier.
		 *
		 * @param resolutionSeconds the bucket width in seconds
		 * @param retentionSeconds how long to keep buckets, in seconds
		 * @param maxBytes the size limit in bytes
		 */
		public Tier {
			if (resolutionSeconds < 1 || retentionSeconds < resolutionSeconds || retentionSeconds > Integer.MAX_VALUE || maxBytes < 1) {
				invalid("tiers require positive resolutionSeconds and maxBytes, and retentionSeconds between the resolution and 2147483647");
			}
		}

		/**
		 * {@return the bucket width in milliseconds}
		 */
		public long widthMs() { return resolutionSeconds * 1000L; }
	}
}
