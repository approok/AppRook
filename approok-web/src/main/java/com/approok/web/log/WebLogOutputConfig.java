package com.approok.web.log;

import java.util.List;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.log.LogOutputConfig;
import com.approok.core.type.LogLevel;

/**
 * Configures the destination, authentication and batch threshold for an HTTP log output provider. Supply collector settings before creating the provider.
 */
public class WebLogOutputConfig implements LogOutputConfig {

	private final int DEFAULT_BATCH_LOG_SIZE = 1;

	/** Enable console print. */
	protected boolean enableConsolePrint;

	private String logCollectorUrl = null;
	private int batchLogSize = DEFAULT_BATCH_LOG_SIZE;
	private String userName;
	private String password;

	private List<LogLevel> logLevels;

	/** Creates a web log output configuration with its default settings. */
	public WebLogOutputConfig() {

	}

	/**
	 * Creates a web log output configuration with the supplied URL.
	 *
	 * @param url URL for this operation
	 */
	public WebLogOutputConfig(String url) {
		setLogCollectorUrl(url);
	}

	/**
	 * Creates a web log output configuration from the supplied input.
	 *
	 * @param jsonObject JSON object containing the input fields
	 * @return the resulting web log output configuration
	 */
	public static WebLogOutputConfig of(JsonObject jsonObject) {
		WebLogOutputConfig eventBusLogOutputConfig = Json.decodeValue(jsonObject.encode(), WebLogOutputConfig.class);
		return eventBusLogOutputConfig;
	}

	@Override
	public boolean consolePrintEnabled() {
		return enableConsolePrint;
	}

	@Override
	public void setEnableConsolePrint(boolean enableConsolePrint) {
		this.enableConsolePrint = enableConsolePrint;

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

	/** {@return the log collector URL} */
	public String getLogCollectorUrl() {
		return logCollectorUrl;
	}

	/**
	 * Sets the log collector URL.
	 *
	 * @param logCollectorUrl new log collector URL
	 */
	public void setLogCollectorUrl(String logCollectorUrl) {
		this.logCollectorUrl = logCollectorUrl;
	}

	/** {@return the user name} */
	public String getUserName() {
		return userName;
	}

	/**
	 * Sets the user name.
	 *
	 * @param userName user name
	 */
	public void setUserName(String userName) {
		this.userName = userName;
	}

	/** {@return the password or encoded verifier used by this operation} */
	public String getPassword() {
		return password;
	}

	/**
	 * Sets the password or encoded verifier used by this operation.
	 *
	 * @param password password or encoded verifier used by this operation
	 */
	public void setPassword(String password) {
		this.password = password;
	}

	/** {@return the batch log size} */
	public int getBatchLogSize() {
		return batchLogSize;
	}

	/**
	 * Sets the batch log size.
	 *
	 * @param batchLogSize new batch log size
	 */
	public void setBatchLogSize(int batchLogSize) {
		this.batchLogSize = batchLogSize;
	}

}
