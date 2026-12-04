package com.approok.log.config;

import java.io.Serializable;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.log.EventBusLogOutputConfig;
import com.approok.provider.core.ConnectionOptions;
import com.approok.security.user.UserRepository;

/**
 * Mutable startup settings for the receiver and log store. Configure the address, queue capacity,
 * and flush size before creating the receiver. Supply persistence options and a user repository
 * separately when using JSON to load the scalar settings.
 *
 * {@snippet :
 * import com.approok.log.config.LoggerConfig;
 *
 * LoggerConfig settings = new LoggerConfig()
 *         .setAnnounceAddress("app-logs")
 *         .setCachedLogCount(2_000)
 *         .setPushBatchSize(200);
 * }
 */
public class LoggerConfig implements Serializable {

	/** Creates a logger configuration with its default settings. */
	public LoggerConfig() {
	}

	/** Default capacity of the receiver queue, in log entries. */
	public static final long DEFAULT_LOGGER_CACHED_LOG_COUNT = 10000;
	/** Default write batch limit for acknowledging stores and flush threshold for legacy stores. */
	public static final long DEFAULT_LOGGER_PUSH_BATCH_SIZE = 1000;

	private static final long serialVersionUID = 7435112600444899079L;

	/** Base event bus announce address. */
	private String announceAddress = EventBusLogOutputConfig.DEFAULT_LOG_ANNOUNCE_ADDRESS;

	/** User repository. */
	@JsonIgnore
	private UserRepository userRepository = null;

	/** Number of entries the local log queue can hold. */
	private long cachedLogCount = DEFAULT_LOGGER_CACHED_LOG_COUNT;

	/** Number of pending entries that triggers a flush attempt. */
	private long pushBatchSize = DEFAULT_LOGGER_PUSH_BATCH_SIZE;

	/**
	 * Settings for exporting logger records over OTLP.
	 */
	private OtlpLogConfig otlp;
	/** Requests majority acknowledgements for writes made through the MongoDB log store. */
	private boolean mongoMajorityWrites;

	/** Data provider connection options. */
	@JsonIgnore
	private ConnectionOptions dataProviderConnectionOptions;

	/**
	 * Decodes scalar receiver settings from a JSON object.
	 *
	 * @param config non-null configuration object
	 * @return decoded settings
	 * @throws com.approok.core.json.JsonDecodeException if the JSON cannot be mapped to these settings
	 */
	public static LoggerConfig of(JsonObject config) {
		return Json.decodeValue(config.encode(), LoggerConfig.class);
	}

	/** {@return the base event bus announce address} */
	public String getAnnounceAddress() {
		return announceAddress;
	}

	/**
	 * Sets the base event bus address shared by senders and the receiver.
	 *
	 * @param announceAddress base address before the level suffix
	 * @return this configuration
	 */
	public LoggerConfig setAnnounceAddress(String announceAddress) {
		this.announceAddress = announceAddress;
		return this;

	}

	/** {@return the number of entries the local log queue can hold} */
	public long getCachedLogCount() {
		return cachedLogCount;
	}

	/**
	 * Sets the capacity of a new receiver's queue. Nonpositive values disable insertion.
	 *
	 * @param cachedLogCount capacity in log entries
	 * @return this configuration
	 */
	public LoggerConfig setCachedLogCount(long cachedLogCount) {
		this.cachedLogCount = cachedLogCount;
		return this;
	}

	/** {@return the data provider connection options} */
	public ConnectionOptions getDataProviderConnectionOptions() {
		return dataProviderConnectionOptions;
	}

	/**
	 * Selects the built-in persistence backend for logger setup.
	 *
	 * @param dataProviderConnectionOptions MongoDB or Couchbase options, or {@code null} to omit built-in persistence
	 * @return this configuration
	 */
	public LoggerConfig setDataProviderConnectionOptions(ConnectionOptions dataProviderConnectionOptions) {
		this.dataProviderConnectionOptions = dataProviderConnectionOptions;
		return this;

	}

	/** {@return the configured write batch limit or legacy flush threshold} */
	public long getPushBatchSize() {
		return pushBatchSize;
	}

	/**
	 * Sets the maximum records per acknowledging-store submission. The receiver also submits
	 * smaller batches on its periodic flush. For legacy stores this is the backlog that
	 * triggers a submission on incoming logs.
	 *
	 * @param pushBatchSize batch limit or threshold, or a nonpositive value to submit all pending records
	 * @return this configuration
	 */
	public LoggerConfig setPushBatchSize(long pushBatchSize) {
		this.pushBatchSize = pushBatchSize;
		return this;
	}

	/** {@return whether acknowledged MongoDB writes request an explicit majority} */
	public boolean isMongoMajorityWrites() {
		return mongoMajorityWrites;
	}

	/**
	 * Uses majority acknowledgement for the MongoDB log writer, with a four-second wait for
	 * write concern. Confirmed replays also require a majority read. The default retains the
	 * connection's write concern. A replay under an unknown server default stays unconfirmed.
	 *
	 * @param enabled whether to use the explicit majority policy
	 * @return this configuration
	 */
	public LoggerConfig setMongoMajorityWrites(boolean enabled) {
		this.mongoMajorityWrites = enabled;
		return this;
	}

	/** {@return the optional startup settings for the OTLP log exporter} */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	public OtlpLogConfig getOtlp() {
		return otlp;
	}

	/**
	 * Selects the optional OTLP export destination and its approved messages.
	 * @param otlp startup settings, or null to keep export disabled
	 * @return this configuration
	 */
	public LoggerConfig setOtlp(OtlpLogConfig otlp) {
		this.otlp = otlp;
		return this;
	}

	/** {@return the user repository} */
	public UserRepository getUserRepository() {
		return userRepository;
	}

	/**
	 * Selects the repository used for role-based HTTP routes.
	 *
	 * @param userRepository configured repository, or {@code null} to omit role-specific route registration
	 */
	public void setUserRepository(UserRepository userRepository) {
		this.userRepository = userRepository;
	}

}
