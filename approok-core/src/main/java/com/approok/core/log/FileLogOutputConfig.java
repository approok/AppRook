package com.approok.core.log;

import com.approok.core.json.Json;
import com.approok.core.json.JsonObject;
import com.approok.core.type.LogLevel;

import java.util.List;

/** Configuration for log output written to files. */
public class FileLogOutputConfig implements LogOutputConfig {

	/** Format selected when opening the rotating file output. */
	public enum Format {
		/** Existing JUL XML records. */
		XML,
		/** UTF-8 JSON objects, one per line. */
		JSON_LINES
	}

	/** Creates a file log output configuration with its default settings. */
	public FileLogOutputConfig() {
	}

	/** Enable console print. */
	protected boolean enableConsolePrint;

	private List<LogLevel> logLevels;

	/** Default local log file name pattern. */
	public static String DEFAULT_LOCAL_LOG_FILE_NAME_PATTERN = "wilabs_%u.%g_";

	/** Default local log file size. */
	public static int DEFAULT_LOCAL_LOG_FILE_SIZE = 3;

	/** Default maximum local file count. */
	public static int DEFAULT_MAX_LOCAL_FILE_COUNT = 30;

	private String localLogFileNamePattern = DEFAULT_LOCAL_LOG_FILE_NAME_PATTERN;

	private int localFileSizeLimit = 1024 * 1024 * DEFAULT_LOCAL_LOG_FILE_SIZE;

	private int maximumLocalFileCount = DEFAULT_MAX_LOCAL_FILE_COUNT;

	private String localLogFilePath = ".";
	private Format format = Format.XML;

	/**
	 * Creates a file log output configuration from the supplied input.
	 *
	 * @param jsonObject JSON object containing the input fields
	 * @return the resulting file log output configuration
	 */
	public static FileLogOutputConfig of(JsonObject jsonObject) {
		FileLogOutputConfig fileLogOutputConfig = Json.decodeValue(jsonObject.encode(), FileLogOutputConfig.class);
		return fileLogOutputConfig;
	}

	/** {@return the format used when the output file opens} */
	public Format getFormat() {
		return format;
	}

	/**
	 * Selects the file format before the output provider is created.
	 * @param format output format, or null for XML
	 * @return this file log output configuration
	 */
	public FileLogOutputConfig setFormat(Format format) {
		this.format = format == null ? Format.XML : format;
		return this;
	}

	@Override
	public boolean consolePrintEnabled() {
		return enableConsolePrint;
	}

	@Override
	public void setEnableConsolePrint(boolean enableConsolePrint) {
		this.enableConsolePrint = enableConsolePrint;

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
	 * @param localLogFileNamePattern pattern used to name output log files
	 *
	 * @return this file log output configuration
	 */
	public FileLogOutputConfig setLocalLogFileNamePattern(String localLogFileNamePattern) {
		this.localLogFileNamePattern = localLogFileNamePattern;
		return this;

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
	 * @return for fluently coding
	 */
	public FileLogOutputConfig setLocalFileSizeLimit(int localFileSizeLimit) {
		this.localFileSizeLimit = 1024 * 1024 * localFileSizeLimit;
		return this;
	}

	/**
	 * Get the maximum number of log files will be created
	 * 
	 * @return for fluently coding
	 */
	public int getMaximumLocalFileCount() {
		return maximumLocalFileCount;
	}

	/**
	 * Set the maximum number of log files will be created
	 *
	 * @param maximumLocalFileCount new maximum local file count
	 * @return for fluently coding
	 */
	public FileLogOutputConfig setMaximumLocalFileCount(int maximumLocalFileCount) {
		this.maximumLocalFileCount = maximumLocalFileCount;
		return this;
	}

	/**
	 * Get the log files path
	 * 
	 * @return for fluently coding
	 */
	public String getLocalLogFilePath() {
		return localLogFilePath;
	}

	/**
	 * Set the log files path
	 *
	 * @param localLogFilePath new local log file path
	 * @return for fluently coding
	 */
	public FileLogOutputConfig setLocalLogFilePath(String localLogFilePath) {
		this.localLogFilePath = localLogFilePath;
		return this;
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
