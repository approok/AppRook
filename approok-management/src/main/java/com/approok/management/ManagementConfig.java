package com.approok.management;

import java.time.Duration;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Mutable settings for the management HTTP endpoint. Defaults bind to loopback
 * on port 9990 with the {@code /mgt} prefix. The user file holds the local administrator.
 */
@JsonIgnoreProperties("authOptions")
public class ManagementConfig {
	static final String DEFAULT_USER_FILE = "management/user.wli";

	/** Creates a management configuration with its default settings. */
	public ManagementConfig() {
	}

	private final String DEFAULT_MANAGEMENT_HOST = "127.0.0.1";
	private final int DEFAULT_MANAGEMENT_PORT = 9990;
	private final String DEFAULT_API_ROOT_PATH = "/mgt";

	private String managementHost = DEFAULT_MANAGEMENT_HOST;
	private int managementPort = DEFAULT_MANAGEMENT_PORT;

	private String apiRootPath = DEFAULT_API_ROOT_PATH;
	private String clusterName;
	private String userFile = DEFAULT_USER_FILE;
	private long telemetryRetentionMs = Duration.ofHours(24).toMillis();
	private int telemetryMaxRecords = 10_000;

	/** {@return the maximum telemetry age in milliseconds, 24 hours by default} */
	public long getTelemetryRetentionMs() {
		return telemetryRetentionMs;
	}

	/**
	 * Sets how long telemetry is retained from the time it was observed.
	 * @param telemetryRetentionMs positive duration in milliseconds
	 */
	public void setTelemetryRetentionMs(long telemetryRetentionMs) {
		if (telemetryRetentionMs <= 0) {
			throw new IllegalArgumentException("managementConfig.telemetryRetentionMs must be positive");
		}
		this.telemetryRetentionMs = telemetryRetentionMs;
	}

	/** {@return the maximum number of retained telemetry records, 10,000 by default} */
	public int getTelemetryMaxRecords() {
		return telemetryMaxRecords;
	}

	/**
	 * Sets the maximum number of records retained in the telemetry cache.
	 * @param telemetryMaxRecords positive record limit
	 */
	public void setTelemetryMaxRecords(int telemetryMaxRecords) {
		if (telemetryMaxRecords <= 0) {
			throw new IllegalArgumentException("managementConfig.telemetryMaxRecords must be positive");
		}
		this.telemetryMaxRecords = telemetryMaxRecords;
	}

	/** {@return the path to the local administrator file} */
	public String getUserFile() {
		return userFile;
	}

	/**
	 * Sets the path to the local administrator file.
	 * @param userFile absolute path or path relative to the working directory
	 */
	public void setUserFile(String userFile) {
		if (userFile == null || userFile.isBlank()) {
			throw new IllegalArgumentException("managementConfig.userFile must be a file path");
		}
		this.userFile = userFile;
	}


	/** {@return the configured cluster name} */
	public String getClusterName() {
		return clusterName;
	}

	/**
	 * Sets the cluster name.
	 * @param clusterName configured value
	 */
	public void setClusterName(String clusterName) {
		this.clusterName = clusterName;
	}

	/** {@return the configured management API root path} */
	public String getApiRootPath() {
		return apiRootPath;
	}

	/**
	 * Sets the management API root path.
	 * @param apiRootPath configured value
	 */
	public void setApiRootPath(String apiRootPath) {
		this.apiRootPath = apiRootPath;
	}


	/** {@return the configured listener bind host} */
	public String getManagementHost() {
		return managementHost;
	}

	/**
	 * Sets the listener bind host.
	 * @param managementHost configured value
	 */
	public void setManagementHost(String managementHost) {
		this.managementHost = managementHost;
	}

	/** {@return the configured listener TCP port} */
	public int getManagementPort() {
		return managementPort;
	}

	/**
	 * Sets the listener TCP port.
	 * @param managementPort configured value
	 */
	public void setManagementPort(int managementPort) {
		this.managementPort = managementPort;
	}

}
