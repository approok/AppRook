package com.approok.core.log;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.approok.core.type.LogLevel;

import java.util.List;

/**
 * Configuration interface for the {@link LogOutputProvider}
 * 
 * @author muharrem ugurelli
 *
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public interface LogOutputConfig {

	/**
	 * Gets the {@link LogLevel}s that will trigger the {@link LogOutputProvider}
	 *
	 * @return the log levels
	 */
	public List<LogLevel> getLogLevels();

	/**
	 * Sets the {@link LogLevel}s that will trigger the {@link LogOutputProvider}
	 *
	 * @param levels new log levels
	 */
	public void setLogLevels(List<LogLevel> levels);

	/**
	 * Is print to console enabled ?
	 *
	 * @return whether the operation succeeded
	 */
	public boolean consolePrintEnabled();

	/**
	 * Enable and disable print to console
	 *
	 * @param enableConsolePrint new enable console print
	 */
	public void setEnableConsolePrint(boolean enableConsolePrint);

	/**
	 * Enable print to console
	 * 
	 * @return for fluently coding
	 */
	default LogOutputConfig enableConsolePrint() {
		setEnableConsolePrint(true);
		return this;
	}

	/**
	 * Disable print to console
	 * 
	 * @return for fluently coding
	 * 
	 */
	default LogOutputConfig disableConsolePrint() {
		setEnableConsolePrint(false);
		return this;
	}

	/** {@return the type} */
	public String getType();
}
