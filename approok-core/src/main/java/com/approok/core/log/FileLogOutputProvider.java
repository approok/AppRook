package com.approok.core.log; 

import com.approok.core.async.Future;
import com.approok.core.async.Promise;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.ErrorManager;
import java.util.logging.FileHandler;
import java.util.logging.Formatter;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

/**
 * This class is implementation of {@link LogOutputProvider} for the local log
 * files
 * 
 * @author muharrem ugurelli
 *
 */
public class FileLogOutputProvider implements LogOutputProvider, AutoCloseable {
	private static final int DEFAULT_JSON_QUEUE_CAPACITY = 1_024;
	private static final int JSON_DRAIN_TIMEOUT_SECONDS = 5;

	/** Default local log file name pattern. */
	public static String DEFAULT_LOCAL_LOG_FILE_NAME_PATTERN = "wilabs_%u.%g_";

	/** Default local log file size. */
	public static int DEFAULT_LOCAL_LOG_FILE_SIZE = 3;

	/** Default maximum local file count. */
	public static int DEFAULT_MAX_LOCAL_FILE_COUNT = 30;

	private String localLogFileNamePattern = DEFAULT_LOCAL_LOG_FILE_NAME_PATTERN;

	private int localFileSizeLimit = 1024 * 1024 * DEFAULT_LOCAL_LOG_FILE_SIZE;

	private int maximumLocalFileCount = DEFAULT_MAX_LOCAL_FILE_COUNT;


	private FileLogOutputConfig config;
	private final ThreadPoolExecutor jsonWriter;
	private final LongAdder rejectedJsonLogs = new LongAdder();
	private final LongAdder failedJsonWrites = new LongAdder();
	private Handler fileHandler;
	private Exception openFailure;
	private Exception jsonWriteFailure;

	private final  java.util.logging.Logger LOGGER = java.util.logging.Logger
			.getLogger(java.util.logging.Logger.GLOBAL_LOGGER_NAME);

	/**
	 * Creates a file log output provider with the supplied configuration.
	 *
	 * @param config settings to use
	 */
	public FileLogOutputProvider(FileLogOutputConfig config) {
		this(config, FileLogOutputProvider::openFileHandler, DEFAULT_JSON_QUEUE_CAPACITY);
	}

	FileLogOutputProvider(FileLogOutputConfig config, HandlerFactory factory, int jsonQueueCapacity) {
		boolean jsonLines = config != null && config.getFormat() == FileLogOutputConfig.Format.JSON_LINES;
		// Reserve one extra slot to close the file after the last accepted write.
		jsonWriter = jsonLines ? new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
				new ArrayBlockingQueue<>(jsonQueueCapacity + 1), Thread.ofPlatform().daemon().name("approok-json-lines").factory()) : null;
		try {
			config(config);
			if (!jsonLines) LOGGER.setUseParentHandlers(false);
			fileHandler = factory.open(config(), jsonLines);
			if (jsonLines) {
				fileHandler.setLevel(Level.ALL);
				fileHandler.setFilter(null);
				fileHandler.setEncoding(StandardCharsets.UTF_8.name());
				fileHandler.setFormatter(new JsonLinesFormatter());
				fileHandler.setErrorManager(new ErrorManager() {
					@Override public void error(String message, Exception cause, int code) {
						jsonWriteFailure = cause == null ? new IOException("JSON Lines log file error " + code) : cause;
					}
				});
			} else {
				fileHandler.setFormatter(new LogFileFormatter());
				LOGGER.addHandler(fileHandler);
			}
		} catch (Exception e) {
			openFailure = e;
			if (fileHandler != null) fileHandler.close();
			if (jsonWriter != null) jsonWriter.shutdown();
			e.printStackTrace();
		}
	}

	private static Handler openFileHandler(FileLogOutputConfig config, boolean jsonLines) throws IOException {
		String timeStamp;
		synchronized (LogOutputProvider.SIMPLE_DATE_FORMAT_UNIFIED) {
			timeStamp = LogOutputProvider.SIMPLE_DATE_FORMAT_UNIFIED.format(new Date());
		}
		String extension = jsonLines ? ".jsonl" : ".log";
		return new FileHandler(config.getLocalLogFilePath() + "/" + timeStamp + "_"
				+ config.getLocalLogFileNamePattern() + extension, config.getLocalFileSizeLimit(),
				config.getMaximumLocalFileCount());
	}

	/**
	 * Opens the log output handler used by the provider.
	 */
	@FunctionalInterface
	interface HandlerFactory {
		Handler open(FileLogOutputConfig config, boolean jsonLines) throws IOException;
	}

	/**
	 * Returns the resulting file log output provider.
	 *
	 * @param enableConsolePrint whether enable console print is enabled
	 * @return the resulting file log output provider
	 */
	public static FileLogOutputProvider defaultFileLogOutputProvider(boolean enableConsolePrint) {
		FileLogOutputConfig config = new FileLogOutputConfig();
		config.setEnableConsolePrint(enableConsolePrint);
		FileLogOutputProvider provider = new FileLogOutputProvider(config);
		provider.config = config;
		return provider;

	}

	@Override
	public Future<Void> writeLog(Log log) {
		if (!canBeWritten(log)) {
			return Future.succeededFuture();
		}
		if (jsonWriter != null) {
			return writeJsonLine(log);
		}
		LOGGER.log(log.getLogLevel().getJavaLogLevel(), log.getMessage());
		printConsole(log);
		return Future.succeededFuture();
	}

	private Future<Void> writeJsonLine(Log log) {
		if (openFailure != null) {
			failedJsonWrites.increment();
			return Future.failedFuture(openFailure);
		}
		try {
			var record = log.toJson().put("logLevel", log.getLogLevel().name());
			Supplier<String> line = record::encode;
			// Log has scalar fields. Freeze subclass values that may contain mutable nested data.
			if (log.getClass() != Log.class) {
				String frozen = record.encode();
				line = () -> frozen;
			}
			return enqueueJsonLine(line, config().consolePrintEnabled() ? log.toString() : null);
		} catch (RuntimeException failure) {
			failedJsonWrites.increment();
			return Future.failedFuture(failure);
		}
	}

	private synchronized Future<Void> enqueueJsonLine(Supplier<String> line, String consoleText) {
		if (jsonWriter.isShutdown() || jsonWriter.getQueue().remainingCapacity() <= 1) {
			rejectedJsonLogs.increment();
			return Future.failedFuture(new RejectedExecutionException("JSON Lines queue is full or closed"));
		}
		var completion = Promise.<Void>promise();
		jsonWriter.execute(() -> publishJsonLine(line, consoleText, completion));
		return completion.future();
	}

	private void publishJsonLine(Supplier<String> line, String consoleText, Promise<Void> completion) {
		try {
			jsonWriteFailure = null;
			fileHandler.publish(new LogRecord(Level.INFO, line.get()));
			if (jsonWriteFailure != null) {
				failedJsonWrites.increment();
				completion.tryFail(jsonWriteFailure);
				return;
			}
			if (consoleText != null) System.out.println(consoleText);
			completion.tryComplete();
		} catch (RuntimeException failure) {
			failedJsonWrites.increment();
			completion.tryFail(failure);
		}
	}

	/** {@return eligible JSON Lines records rejected because the queue was full or closed} */
	public long getRejectedJsonLogCount() {
		return rejectedJsonLogs.sum();
	}

	/** {@return the number of JSON Lines records that failed during preparation or file output} */
	public long getFailedJsonWriteCount() {
		return failedJsonWrites.sum();
	}

	/**
	 * Closes the XML handler or starts draining JSON Lines in the background. At shutdown,
	 * wait for JSON Lines with {@link #awaitTermination(long, TimeUnit)} off the event loop.
	 */
	@Override
	public synchronized void close() {
		if (jsonWriter != null) {
			if (!jsonWriter.isShutdown()) {
				jsonWriter.execute(fileHandler::close);
				jsonWriter.shutdown();
			}
			return;
		}
		if (fileHandler != null) {
			LOGGER.removeHandler(fileHandler);
			fileHandler.close();
			fileHandler = null;
		}
	}

	/**
	 * Waits for queued JSON Lines writes and the file close after {@link #close()}.
	 * @param timeout maximum wait
	 * @param unit unit of the timeout
	 * @return true when the JSON Lines worker has terminated, or when using XML
	 * @throws InterruptedException if the caller is interrupted while waiting
	 */
	public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
		return jsonWriter == null || jsonWriter.awaitTermination(timeout, unit);
	}

	/**
	 * Closes a set of owned JSON Lines outputs and waits for their writers off the event loop.
	 * The completion runs on the closing thread, or immediately when the list is empty.
	 * @param outputs JSON Lines providers to close
	 * @param completion receives null on completion or the drain failure
	 */
	public static void closeJsonOutputs(List<FileLogOutputProvider> outputs, Consumer<Throwable> completion) {
		if (outputs.isEmpty()) {
			completion.accept(null);
			return;
		}
		var owned = List.copyOf(outputs);
		Thread.startVirtualThread(() -> {
			Throwable failure = null;
			try {
				owned.forEach(FileLogOutputProvider::close);
				long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(JSON_DRAIN_TIMEOUT_SECONDS);
				for (var output : owned) {
					if (!output.awaitTermination(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
						throw new TimeoutException("Timed out draining configured JSON Lines logs");
					}
				}
			} catch (InterruptedException interrupted) {
				Thread.currentThread().interrupt();
				failure = interrupted;
			} catch (Exception closeFailure) {
				failure = closeFailure;
			}
			completion.accept(failure);
		});
	}

	/**
	 * Encodes each log record as a separate JSON line.
	 */
	private static final class JsonLinesFormatter extends Formatter {
		@Override
		public String format(LogRecord record) {
			return record.getMessage() + "\n";
		}
	}

	/**
	 * Set the local log file name pattern
	 * <p>
	 * A pattern consists of a string that includes the following special components
	 * that will be replaced at runtime:
	 * <p>
	 * "/" the local pathname separator
	 * <p>
	 * "%t" the system temporary directory
	 * <p>
	 * "%h" the value of the "user.home" system property
	 * <p>
	 * "%g" the generation number to distinguish rotated logs
	 * <p>
	 * "%u" a unique number to resolve conflicts
	 * <p>
	 * "%%" translates to a single percent sign "%"
	 * <p>
	 * If no "%g" field has been specified and the file count is greater than one,
	 * then the generation number will be added to the end of the generated
	 * filename, after a dot. Thus for example a pattern of "%t/java%g.log" with a
	 * count of 2 would typically cause log files to be written on Solaris to
	 * /var/tmp/java0.log and /var/tmp/java1.log whereas on Windows 95 they would be
	 * typically written to C:\TEMP\java0.log and C:\TEMP\java1.log
	 * <p>
	 * Generation numbers follow the sequence 0, 1, 2, etc.
	 * <p>
	 * Normally the "%u" unique field is set to 0. However, if the FileHandler tries
	 * to open the filename and finds the file is currently in use by another
	 * process it will increment the unique number field and try again. This will be
	 * repeated until FileHandler finds a file name that is not currently in use. If
	 * there is a conflict and no "%u" field has been specified, it will be added at
	 * the end of the filename after a dot. (This will be after any automatically
	 * added generation number.)
	 * <p>
	 * Thus if three processes were all trying to log to fred%u.%g.txt then they
	 * might end up using fred0.0.txt, fred1.0.txt, fred2.0.txt as the first file in
	 * their rotating sequences.
	 * <p>
	 * Note that the use of unique ids to avoid conflicts is only guaranteed to work
	 * reliably when using a local disk file system.
	 *
	 * @return the local log file name pattern
	 */
	public String getLocalLogFileNamePattern() {
		return localLogFileNamePattern;
	}

	/**
	 * Set the local log file name pattern
	 *
	 * @param localLogFileNamePattern new local log file name pattern
	 */
	public void setLocalLogFileNamePattern(String localLogFileNamePattern) {
		this.localLogFileNamePattern = localLogFileNamePattern;
	}

	/**
	 * Get the local file size limit in MB
	 *
	 * @return the local file size limit
	 */
	public int getLocalFileSizeLimit() {
		return localFileSizeLimit;
	}

	/**
	 * Set the local file size limit in MB
	 *
	 * @param localFileSizeLimit new local file size limit
	 */
	public void setLocalFileSizeLimit(int localFileSizeLimit) {
		this.localFileSizeLimit = 1024 * 1024 * localFileSizeLimit;
	}

	/**
	 * Get the maximum number of log files will be created
	 *
	 * @return the maximum local file count
	 */
	public int getMaximumLocalFileCount() {
		return maximumLocalFileCount;
	}

	/**
	 * Set the maximum number of log files will be created
	 *
	 * @param maximumLocalFileCount new maximum local file count
	 */
	public void setMaximumLocalFileCount(int maximumLocalFileCount) {
		this.maximumLocalFileCount = maximumLocalFileCount;
	}



	@Override
	public FileLogOutputConfig config() {
		return this.config;
	}

	@Override
	public LogOutputProvider config(LogOutputConfig config) {
		this.config = (FileLogOutputConfig) config;
		return this;
	}

}
