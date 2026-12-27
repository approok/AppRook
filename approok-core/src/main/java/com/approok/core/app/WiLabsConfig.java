package com.approok.core.app;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.telemetry.AppRookTelemetryConfig;
import com.approok.core.telemetry.TelemetryConfig;
import com.approok.core.telemetry.WiTelemetryConfig;
import com.fasterxml.jackson.annotation.JsonGetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
import com.fasterxml.jackson.databind.JsonNode;

import java.io.Serializable;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/**
 * Settings consumed during application bootstrap. Start with {@link #defaultConfig()}
 * to populate context and worker thread counts, then apply cache and runtime settings.
 *
 * @deprecated Use {@link AppRookConfig}.
 */
@Deprecated
public class WiLabsConfig implements Serializable {

	/** Creates runtime settings with the AppRook defaults. */
	public WiLabsConfig() {
	}

	private static final long serialVersionUID = -7723152785361896352L;
	// Register the first view without acquiring the caller's configuration monitor.
	private static final AtomicReferenceFieldUpdater<WiLabsConfig, AppRookConfig.LegacyView> LEGACY_VIEW =
			AtomicReferenceFieldUpdater.newUpdater(WiLabsConfig.class, AppRookConfig.LegacyView.class, "appRookConfigView");
	private transient volatile AppRookConfig.LegacyView appRookConfigView;
	/** Default thread count. */
	public static final int DEFAULT_THREAD_COUNT = 80;
	/** Default worker thread count. */
	public static final int DEFAULT_WORKER_THREAD_COUNT = 80;

	/** Context thread count. */
	private int contextThreadCount;
	/** Worker thread count. */
	private int workerThreadCount;
	/** Process-local startup policy, excluded from the legacy Java serialized form. */
	private transient volatile com.approok.core.socket.tcp.TcpMemoryBudget.Settings tcpMemory;

	/** {@return the inbound transport budget for this runtime} */
	public com.approok.core.socket.tcp.TcpMemoryBudget.Settings getTcpMemory() {
		return tcpMemory == null ? com.approok.core.socket.tcp.TcpMemoryBudget.Settings.defaults() : tcpMemory;
	}

	/** @param settings finite TCP budget to apply before starting this context */
	public void setTcpMemory(com.approok.core.socket.tcp.TcpMemoryBudget.Settings settings) {
		tcpMemory = java.util.Objects.requireNonNull(settings);
	}
	/** Explicit startup selections, kept outside the legacy Java serialized form. */
	private transient volatile SecurityProfile javaSecurityProfile;
	private transient SecurityProfile jsonSecurityProfile;
	/**
	 * Legacy producer settings used when the unified telemetry configuration is absent.
	 */
	private WiTelemetryConfig wiTelemetryConfig;
	/**
	 * Settings for runtime telemetry collection and reporting.
	 */
	private TelemetryConfig telemetryConfig;
	/** Cache persistence directory. */
	private String cachePersistenceDirectory;
	/** Cache journal maximum bytes. */
	private long cacheJournalMaxBytes = 256L * 1024 * 1024;
    /** Cache aggregate limits. */
    private com.approok.cache.query.aggregate.AggregateLimits cacheAggregateLimits = new com.approok.cache.query.aggregate.AggregateLimits();
    /** Cache aggregate maximum concurrent. */
    private int cacheAggregateMaxConcurrent = 4;
    /** Cache snapshot policy. */
    private com.approok.cache.snapshot.SnapshotPolicy cacheSnapshotPolicy = new com.approok.cache.snapshot.SnapshotPolicy();

	final AppRookConfig appRookConfigView() {
		AppRookConfig.LegacyView view = appRookConfigView;
		return view == null ? registerAppRookConfigView(new AppRookConfig.LegacyView(this)) : view;
	}

	final AppRookConfig registerAppRookConfigView(AppRookConfig.LegacyView view) {
		return LEGACY_VIEW.compareAndSet(this, null, view) ? view : appRookConfigView;
	}

    /**
     * Opt-in immutable views. Independent of ordinary caches and cache WAL. Configure before deployment.
     *
     * @return the cache snapshot policy
     */
    public com.approok.cache.snapshot.SnapshotPolicy getCacheSnapshotPolicy() { return cacheSnapshotPolicy; }
    /**
     * Copies a snapshot storage policy for deployment.
     * @param value non-null snapshot policy
     */
    public void setCacheSnapshotPolicy(com.approok.cache.snapshot.SnapshotPolicy value) {
        cacheSnapshotPolicy = java.util.Objects.requireNonNull(value).copy();
    }

    /**
     * Store-side ceilings, also applied to local calls. Configure before deployment.
     *
     * @return the cache aggregate limits
     */
    public com.approok.cache.query.aggregate.AggregateLimits getCacheAggregateLimits() { return cacheAggregateLimits; }
    /**
     * Stores the receiving node's scalar count budgets by reference.
     * @param value non-null budgets to apply before deployment
     */
    public void setCacheAggregateLimits(com.approok.cache.query.aggregate.AggregateLimits value) {
        cacheAggregateLimits = java.util.Objects.requireNonNull(value);
    }
    /**
     * Includes admitted work waiting on the shared worker group; excess calls fail without queuing.
     *
     * @return the cache aggregate maximum concurrent
     */
    public int getCacheAggregateMaxConcurrent() { return cacheAggregateMaxConcurrent; }
    /**
     * Sets the admission limit for scalar counts, including admitted work waiting on a worker.
     * @param value positive request count
     * @throws IllegalArgumentException if the value is zero or negative
     */
    public void setCacheAggregateMaxConcurrent(int value) {
        if (value <= 0) throw new IllegalArgumentException("cacheAggregateMaxConcurrent must be positive");
        cacheAggregateMaxConcurrent = value;
    }

	/**
	 * Optional durable storage root. Null (the default) disables disk writes and recovery.
	 * Set a non-null directory before deployment to opt into durable cache/outbox recovery.
	 * Storage is namespaced by cluster and node name. Each logical node must retain the
	 * same root/name across restarts; instances with the same name need separate roots/volumes.
	 * LOCAL caches are not persisted. Disabling persistence does not delete existing files.
	 *
	 * @return the cache persistence directory
	 */
	public String getCachePersistenceDirectory() { return cachePersistenceDirectory; }
	/**
	 * Sets the root directory for cluster cache journal files before deployment.
	 * @param directory nonblank directory path, or null to disable persistence
	 * @throws IllegalArgumentException if the directory is blank
	 */
	public void setCachePersistenceDirectory(String directory) {
		if (directory != null && directory.isBlank())
			throw new IllegalArgumentException("cachePersistenceDirectory must be a non-blank path or null to disable persistence");
		cachePersistenceDirectory = directory;
	}
	/**
	 * Per-cache WAL limit. Atomic compaction temporarily needs space for a second image.
	 *
	 * @return the cache journal maximum bytes
	 */
	public long getCacheJournalMaxBytes() { return cacheJournalMaxBytes; }
	/**
	 * Sets the maximum per-cache journal size.
	 * @param bytes journal cap in bytes, at least 4096
	 * @throws IllegalArgumentException if the value is below 4096
	 */
	public void setCacheJournalMaxBytes(long bytes) {
		if (bytes < 4096) throw new IllegalArgumentException("cacheJournalMaxBytes must be at least 4096");
		cacheJournalMaxBytes = bytes;
	}

	/** {@return a new configuration with the standard thread counts} */
	public static WiLabsConfig defaultConfig() {
		WiLabsConfig appConfig = new WiLabsConfig();
		appConfig.setContextThreadCount(DEFAULT_THREAD_COUNT);
		appConfig.setWorkerThreadCount(DEFAULT_WORKER_THREAD_COUNT);
		return appConfig;
	}
	
	/**
	 * Creates a labs configuration from the supplied input.
	 *
	 * @param config JSON object containing the configuration
	 * @return the resulting runtime configuration
	 */
	public static WiLabsConfig of(JsonObject config) {
		WiLabsConfig wiLabsConfig = Json.decodeValue(config.encode(), WiLabsConfig.class);
		return wiLabsConfig;
	}

	/**
	 * Resolves the profile this configuration supplies for the next application startup.
	 *
	 * @return the selected profile, defaulting to Production
	 * @throws IllegalArgumentException if an explicit selection is invalid or selections conflict
	 */
	@JsonIgnore
	public SecurityProfile getSecurityProfile() {
		return SecurityProfile.resolve(configuredSecurityProfile());
	}

	/**
	 * Sets an explicit startup profile before constructing or deploying the application.
	 * Supply the profile again after reading a Java serialized configuration.
	 *
	 * @param profile the profile to select
	 * @throws IllegalArgumentException if the profile is null
	 */
	@JsonIgnore
	public void setSecurityProfile(SecurityProfile profile) {
		if (profile == null) {
			throw new IllegalArgumentException("securityProfile must specify Production, Development or Legacy");
		}
		this.javaSecurityProfile = profile;
	}

	@JsonGetter("securityProfile")
	@JsonInclude(JsonInclude.Include.NON_NULL)
	SecurityProfile configuredSecurityProfile() {
		SecurityProfile javaProfile = javaSecurityProfile;
		if (javaProfile != null && jsonSecurityProfile != null && javaProfile != jsonSecurityProfile) {
			throw new IllegalArgumentException("Conflicting Java and JSON securityProfile selections");
		}
		return javaProfile == null ? jsonSecurityProfile : javaProfile;
	}

	@JsonSetter("securityProfile")
	private void readSecurityProfile(JsonNode value) {
		this.jsonSecurityProfile = SecurityProfile.fromJson(value == null ? null : value.textValue());
	}

	/** {@return the optional legacy telemetry producer settings} */
	public WiTelemetryConfig getWiTelemetryConfig() {
		return wiTelemetryConfig;
	}

	/**
	 * Supplies legacy producer settings for fields omitted from the versioned configuration.
	 *
	 * @param wiTelemetryConfig the telemetry producer configuration
	 */
	public void setWiTelemetryConfig(WiTelemetryConfig wiTelemetryConfig) {
		this.wiTelemetryConfig = wiTelemetryConfig;
	}

	/** {@return the optional versioned telemetry overrides} */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public TelemetryConfig getTelemetryConfig() {
		return telemetryConfig;
	}

	/**
	 * Supplies the versioned telemetry configuration before deployment.
	 *
	 * @param telemetryConfig the telemetry settings to use
	 */
	@JsonSetter(nulls = Nulls.FAIL)
	public void setTelemetryConfig(TelemetryConfig telemetryConfig) {
		this.telemetryConfig = telemetryConfig;
	}

	/** {@return validated producer settings after applying versioned overrides} */
	public WiTelemetryConfig resolveTelemetryProducer() {
		if (telemetryConfig != null) return telemetryConfig.resolveProducer(wiTelemetryConfig);
		return (wiTelemetryConfig == null ? new AppRookTelemetryConfig() : wiTelemetryConfig).validate();
	}

	/** {@return the context thread count} */
	public int getContextThreadCount() {
		return contextThreadCount;
	}

	/**
	 * Sets the context thread count.
	 *
	 * @param contextThreadCount new context thread count
	 */
	public void setContextThreadCount(int contextThreadCount) {
		this.contextThreadCount = contextThreadCount;
	}

	/** {@return the worker thread count} */
	public int getWorkerThreadCount() {
		return workerThreadCount;
	}

	/**
	 * Sets the worker thread count.
	 *
	 * @param workerThreadCount new worker thread count
	 */
	public void setWorkerThreadCount(int workerThreadCount) {
		this.workerThreadCount = workerThreadCount;
	}
}
