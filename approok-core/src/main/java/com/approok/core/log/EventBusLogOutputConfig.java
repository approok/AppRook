package com.approok.core.log;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.LogLevel;

import java.util.List;

/** Configuration for publishing log records through the event bus. */
public class EventBusLogOutputConfig implements LogOutputConfig {

	/** Enable console print. */
	protected boolean enableConsolePrint;

	/** Default log announce address. */
	public static final String DEFAULT_LOG_ANNOUNCE_ADDRESS = "announce-wi-log";

	private String logAnnounceAddress = DEFAULT_LOG_ANNOUNCE_ADDRESS;

	private List<LogLevel> logLevels;

	/** Creates an event bus log output configuration with its default settings. */
	public EventBusLogOutputConfig() {

	}

	/**
	 * Creates an event bus log output configuration from the supplied input.
	 *
	 * @param jsonObject JSON object containing the input fields
	 * @return the resulting event bus log output configuration
	 */
	public static EventBusLogOutputConfig of(JsonObject jsonObject) {
		EventBusLogOutputConfig eventBusLogOutputConfig = Json.decodeValue(jsonObject.encode(), EventBusLogOutputConfig.class);
		return eventBusLogOutputConfig;
	}

	/**
	 * Creates an event bus log output configuration with the supplied announce address.
	 *
	 * @param announceAddress announce address for this operation
	 */
	public EventBusLogOutputConfig(String announceAddress) {
		setLogAnnounceAddress(announceAddress);
	}

	@Override
	public boolean consolePrintEnabled() {
		return enableConsolePrint;
	}

	@Override
	public void setEnableConsolePrint(boolean enableConsolePrint) {
		this.enableConsolePrint = enableConsolePrint;

	}

	/** {@return the log announce address} */
	public String getLogAnnounceAddress() {
		return logAnnounceAddress;
	}

	/**
	 * Sets the log announce address.
	 *
	 * @param logAnnounceAddress new log announce address
	 */
	public void setLogAnnounceAddress(String logAnnounceAddress) {
		this.logAnnounceAddress = logAnnounceAddress;
	}

	@Override
	public String getType() {
		return null;
	}

	@Override
	public List<LogLevel> getLogLevels() {
		this.logLevels = logLevels == null ? LogLevel.getAll() : logLevels;
		return logLevels;
	}

	@Override
	public void setLogLevels(List<LogLevel> levels) {
		this.logLevels = levels;

	}

}
