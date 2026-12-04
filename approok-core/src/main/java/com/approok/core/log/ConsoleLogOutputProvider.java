package com.approok.core.log;

import com.approok.core.async.Future;
import com.approok.core.type.LogLevel;

import java.util.List;

/**
 * This class is basic implementation of {@link LogOutputProvider} for the
 * console log
 * 
 * @author muharrem ugurelli
 *
 */
public class ConsoleLogOutputProvider implements LogOutputProvider {

	/** Creates a provider for console log output. */
	public ConsoleLogOutputProvider() {
	}

	private ConsoleLogOutputConfig config;

	/**
	 * Returns the resulting console log output provider.
	 *
	 * @param logLevels log levels for this operation
	 * @return the resulting console log output provider
	 */
	public static ConsoleLogOutputProvider defaultConsoleLogOutputProvider(List<LogLevel> logLevels) {
		ConsoleLogOutputProvider provider = new ConsoleLogOutputProvider();
		ConsoleLogOutputConfig config = new ConsoleLogOutputConfig();
		config.setEnableConsolePrint(true);
		config.setLogLevels(logLevels);
		provider.config(config);
		return provider;
	}

	/** {@return the default console log output provider} */
	public static ConsoleLogOutputProvider defaultConsoleLogOutputProvider() {
		return defaultConsoleLogOutputProvider(LogLevel.getAll());
	}

	@Override
	public Future<Void> writeLog(Log log) {
		try {
			if (canBeWritten(log)) printConsole(log);
			return Future.succeededFuture();
		} catch (Exception error) {
			return Future.failedFuture(error);
		}
	}

	@Override
	public LogOutputConfig config() {
		return config;
	}

	@Override
	public LogOutputProvider config(LogOutputConfig config) {
		this.config = (ConsoleLogOutputConfig) config;
		return this;
	}

}
