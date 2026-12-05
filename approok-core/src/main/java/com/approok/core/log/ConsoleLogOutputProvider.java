package com.approok.core.log;

import com.approok.core.async.Future;
import com.approok.core.async.Promise;
import com.approok.core.type.LogLevel;
import com.approok.core.utils.ANSI;

import io.netty.util.concurrent.FastThreadLocalThread;
import io.netty.util.internal.ThreadExecutorMap;

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * This class is basic implementation of {@link LogOutputProvider} for the
 * console log
 * 
 * @author muharrem ugurelli
 *
 */
public class ConsoleLogOutputProvider implements LogOutputProvider {
	private static final int QUEUE_CAPACITY = 1_024;
	private static final ThreadPoolExecutor CONSOLE = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
			new ArrayBlockingQueue<>(QUEUE_CAPACITY), Thread.ofPlatform().daemon().name("approok-console").factory());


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
			if (!canBeWritten(log)) return Future.succeededFuture();
			// An extension can replace the inherited print hook. Run that hook on the same writer.
			if (getClass() != ConsoleLogOutputProvider.class) return dispatch(() -> printConsole(log));
			return writeConsole(log);
		} catch (Exception error) {
			return Future.failedFuture(error);
		}
	}

	/**
	 * Writes synchronously for command-line callers. Netty callers enqueue a formatted
	 * snapshot so a blocked output stream cannot stall I/O. A full queue fails the write.
	 */
	static Future<Void> writeConsole(Log log) {
		String color = switch (log.getLogLevel()) {
			case ERROR -> ANSI.ANSI_BRIGHT_RED;
			case INFO -> ANSI.ANSI_BRIGHT_BLUE;
			case TRACE -> ANSI.ANSI_BRIGHT_PURPLE;
			case WARNING -> ANSI.ANSI_BRIGHT_YELLOW;
			case DEBUG -> ANSI.ANSI_BG_RED;
			default -> ANSI.ANSI_WHITE;
		};
		String line = color + log + ANSI.ANSI_RESET;
		var destination = System.out;
		return dispatch(() -> destination.println(line));
	}

	private static Future<Void> dispatch(Runnable print) {
		if (ThreadExecutorMap.currentExecutor() == null && !(Thread.currentThread() instanceof FastThreadLocalThread)) {
			print.run();
			return Future.succeededFuture();
		}

		var written = Promise.<Void>promise();
		try {
			CONSOLE.execute(() -> {
				try {
					print.run();
					written.tryComplete();
				} catch (RuntimeException failure) {
					written.tryFail(failure);
				}
			});
		} catch (RejectedExecutionException overflow) {
			written.tryFail(overflow);
		}
		return written.future();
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
