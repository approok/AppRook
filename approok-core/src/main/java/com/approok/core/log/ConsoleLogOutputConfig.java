package com.approok.core.log;

import com.approok.core.type.LogLevel;

import java.util.List;

/** Configuration for log output written to the console. */
public class ConsoleLogOutputConfig implements LogOutputConfig {

	private List<LogLevel> logLevels;
	private boolean enableConsolePrint;

	/** Creates a console log output configuration with its default settings. */
	public ConsoleLogOutputConfig() {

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

}
