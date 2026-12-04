package com.approok.core.telemetry;

import java.io.Serializable;
import java.time.DateTimeException;
import java.time.ZoneId;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Calendar and resource limits for the Gateway source-address estimates.
 *
 * @param dailyEnabled whether daily estimates are enabled
 * @param monthlyEnabled whether monthly estimates are enabled
 * @param timeZone the time zone used to close calendar-based buckets
 * @param precision the precision used for distinct-count estimates
 * @param dailyRetention the number of daily estimates to keep
 * @param monthlyRetention the number of monthly estimates to keep
 * @param maxGatewayBytes the byte budget for estimates on a gateway
 * @param maxDiskBytes the storage budget in bytes
 * @param pollIntervalMs the polling interval in milliseconds
 * @param keyFile the path to the configured key file
 * @param gatewayId the identifier of the gateway
 * @param directory the path where history is stored, or {@code null} for the default
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record GatewayUniqueIpConfig(boolean dailyEnabled, boolean monthlyEnabled, String timeZone, int precision,
		int dailyRetention, int monthlyRetention, int maxGatewayBytes, int maxDiskBytes, int pollIntervalMs,
		String keyFile, String gatewayId, String directory) implements Serializable {
	public static final int DEFAULT_PRECISION = 12;
	public static final int DEFAULT_DAILY_RETENTION = 32;
	public static final int DEFAULT_MONTHLY_RETENTION = 6;
	public static final int DEFAULT_GATEWAY_BYTES = 256 * 1024;
	public static final int DEFAULT_DISK_BYTES = 16 * 1024 * 1024;
	public static final int DEFAULT_POLL_MS = 15_000;
	public static final int MAX_GATEWAY_BYTES = 384 * 1024;

	/**
	 * Validates the calendar zone, retention limits, and available sketch storage.
	 *
	 * @param dailyEnabled whether daily estimates are enabled
	 * @param monthlyEnabled whether monthly estimates are enabled
	 * @param timeZone the time zone used to close calendar-based buckets
	 * @param precision the precision used for distinct-count estimates
	 * @param dailyRetention the number of daily estimates to keep
	 * @param monthlyRetention the number of monthly estimates to keep
	 * @param maxGatewayBytes the byte budget for estimates on a gateway
	 * @param maxDiskBytes the storage budget in bytes
	 * @param pollIntervalMs the polling interval in milliseconds
	 * @param keyFile the path to the configured key file
	 * @param gatewayId the identifier of the gateway
	 * @param directory the path where history is stored, or {@code null} for the default
	 * @throws IllegalArgumentException if a setting is invalid or the retained sketches do not fit
	 */
	public GatewayUniqueIpConfig {
		try { timeZone = ZoneId.of(timeZone).getId(); }
		catch (DateTimeException | NullPointerException invalid) { throw invalid("timeZone", "must be a valid zone ID"); }
		bounded("precision", precision, 8, 16);
		bounded("dailyRetention", dailyRetention, 1, 90);
		bounded("monthlyRetention", monthlyRetention, 1, 24);
		bounded("maxGatewayBytes", maxGatewayBytes, 256, MAX_GATEWAY_BYTES);
		bounded("maxDiskBytes", maxDiskBytes, 64 * 1024, 64 * 1024 * 1024);
		bounded("pollIntervalMs", pollIntervalMs, 250, 300_000);
		long slots = (dailyEnabled ? dailyRetention : 0) + (monthlyEnabled ? monthlyRetention : 0);
		if (slots * (1 << precision) > maxGatewayBytes) {
			throw invalid("maxGatewayBytes", "must fit all enabled retained periods at the configured precision");
		}
		if (gatewayId != null && !validId(gatewayId)) throw invalid("gatewayId", "must match [a-zA-Z0-9_-]{1,128}");
		if (directory != null && directory.isBlank()) throw invalid("directory", "must not be blank");
		if (keyFile != null && keyFile.isBlank()) throw invalid("keyFile", "must not be blank");
	}

	/**
	 * {@return whether daily or monthly source-address estimation is enabled}
	 */
	public boolean enabled() { return dailyEnabled || monthlyEnabled; }
	/**
	 * {@return the configured calendar time zone}
	 */
	public ZoneId zone() { return ZoneId.of(timeZone); }
	/**
	 * Checks whether a value can be used as the gateway identifier.
	 *
	 * @param value the candidate identifier, which may be {@code null}
	 * @return whether it contains 1 to 128 ASCII letters, digits, underscores or hyphens
	 */
	public static boolean validId(String value) { return value != null && value.matches("[a-zA-Z0-9_-]{1,128}"); }

	private static void bounded(String name, int value, int min, int max) {
		if (value < min || value > max) throw invalid(name, "must be between " + min + " and " + max);
	}

	private static IllegalArgumentException invalid(String name, String message) {
		return new IllegalArgumentException("telemetryConfig.gatewayUniqueIp." + name + " " + message);
	}
}
