package com.approok.core.log;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.approok.core.json.JsonObject;
import com.approok.core.socket.SocketAddress;
import com.approok.core.telemetry.TraceContext;
import com.approok.core.type.LogLevel;
import com.approok.core.utils.Util;
import org.apache.commons.lang3.StringUtils;

import java.io.Serializable;
import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoField;
import java.util.Date;
import java.util.Map;
import java.util.logging.LogRecord;

/** Runtime log record with metadata for AppRook log outputs. */
public class Log extends LogRecord implements Serializable {

	/** Log level. */
	private LogLevel logLevel;
	/** System. */
	private boolean system;
	/** Date. */
	private Date date;
	/** Timestamp in epoch milliseconds. */
	private long timeStamp;
	/** Identifier used to correlate related records. */
	private String trackingId;
	/**
	 * The trace header associated with the log record, when present.
	 */
	private String traceparent;
	/**
	 * The service name recorded at the source of the log.
	 */
	private String sourceName;
	/**
	 * The hostname recorded at the source of the log.
	 */
	private String sourceHost;
	/** Method name. */
	private String methodName;
	/** Line number. */
	private int lineNumber;
	/** Module name. */
	private String moduleName;
	/** Class loader name. */
	private String classLoaderName;
	/** File name. */
	private String fileName;
	/** Hash. */
	private String hash;
	/** Date format. */
	public  DateTimeFormatter mDateFormat =DateTimeFormatter.ofPattern("yyyy-MM-dd"); 
	
	private static final long serialVersionUID = 6316486999526908770L;

	/**
	 * Creates a log with the supplied level and message.
	 *
	 * @param level level for this operation
	 * @param msg message text
	 */
	public Log(LogLevel level, String msg) {

		super(level.getJavaLogLevel(), msg);

		this.logLevel = level;

		JsonObject jsonObject = new JsonObject();

		int stackLevel = 0;
		boolean passLogger = false;
		for (int i = 0; i < Thread.currentThread().getStackTrace().length; i++) {
			StackTraceElement entry = Thread.currentThread().getStackTrace()[i];
			passLogger = !passLogger ? entry.getClassName().equals(LoggerImpl.class.getName()) : true;
			if (passLogger && !entry.getClassName().equals(LoggerImpl.class.getName())) {
				stackLevel = i;
				break;
			}
		}

		this.setSourceClassName(Thread.currentThread().getStackTrace()[stackLevel].getClassName());
		this.setMethodName(Thread.currentThread().getStackTrace()[stackLevel].getMethodName());
		this.setLineNumber(Thread.currentThread().getStackTrace()[stackLevel].getLineNumber());
		this.setModuleName(Thread.currentThread().getStackTrace()[stackLevel].getModuleName());
		this.setClassLoaderName(Thread.currentThread().getStackTrace()[stackLevel].getClassLoaderName());
		this.setFileName(Thread.currentThread().getStackTrace()[stackLevel].getFileName());
		this.setHash(Util.generateMD5(jsonObject.encode()));
		this.setInstant(Instant.now());
		this.setDate(Date.from(getInstant()));
		
		jsonObject.put("hash", Util.generateMD5(jsonObject.encode()));

	}

	/**
	 * Encodes the fields of this log as a JSON object.
	 *
	 * @return JSON object containing the serialized fields
	 */
	public JsonObject toJson() {

		JsonObject result = new JsonObject();
		result.put("message", getMessage());
		result.put("logLevel", logLevel.name());
		result.put("system", system);
		result.put("date", getInstant());
		result.put("timeStamp", getInstant().toEpochMilli());
		result.put("trackingId", trackingId);
		if (traceparent != null) result.put("traceparent", traceparent);
		result.put("methodName", methodName);
		result.put("lineNumber", lineNumber);
		result.put("moduleName", moduleName);
		result.put("classLoaderName", classLoaderName);
		result.put("fileName", fileName);
		result.put("hash", hash);
		writeSource(result);
		return result;

	}

	/**
	 * Creates a log from the supplied JSON.
	 *
	 * @param object value to process
	 * @return the resulting log
	 * @throws Exception the operation reports an error
	 */
	public static Log fromJson(JsonObject object) throws Exception {

		Log log = new Log(LogLevel.valueOf(object.getString("logLevel")), object.getString("message"));
		Instant logTime = Instant.ofEpochMilli(object.getLong("timeStamp"));
		log.setSystem(false);
		log.setDate(Date.from(logTime));
		log.setInstant(logTime);
		log.setTimeStamp(object.getLong("timeStamp"));
		log.setTrackingId(object.getString("trackingId"));
		log.setTraceparent(object.getString("traceparent"));
		log.setMethodName(object.getString("methodName"));
		log.setLineNumber(object.getInteger("lineNumber"));
		log.setModuleName(object.getString("moduleName"));
		log.setFileName(object.getString("fileName"));
		log.setHash(object.getString("hash"));
		log.readSource(object);
		return log;

	}

	/**
	 * Writes the optional producer name and host to the supplied JSON record.
	 *
	 * @param record the record to encode or publish
	 */
	protected final void writeSource(JsonObject record) {
		if (sourceName != null) record.put("sourceName", sourceName);
		if (sourceHost != null) record.put("sourceHost", sourceHost);
	}

	/**
	 * Reads producer metadata, including the structured host used by EventBus outputs.
	 *
	 * @param record the record to encode or publish
	 */
	protected final void readSource(JsonObject record) {
		sourceName = record.getValue("sourceName") instanceof String name ? name : null;
		Object host = record.getValue("sourceHost");
		if (host instanceof SocketAddress address) {
			sourceHost = address.host();
		} else if (host instanceof JsonObject || host instanceof Map<?, ?>) {
			JsonObject address = record.getJsonObject("sourceHost");
			sourceHost = address.getString("host", address.getString("hostName"));
		} else {
			sourceHost = host instanceof String hostname ? hostname : null;
		}
	}

	/** {@return the producer application name, or null if absent} */
	public String getSourceName() {
		return sourceName;
	}

	/**
	 * Sets the producer application name.
	 * @param sourceName producer name, or null to clear it
	 */
	public void setSourceName(String sourceName) {
		this.sourceName = sourceName;
	}

	/** {@return the producer host, or null if absent} */
	public String getSourceHost() {
		return sourceHost;
	}

	/**
	 * Sets the producer host.
	 * @param sourceHost producer host, or null to clear it
	 */
	public void setSourceHost(String sourceHost) {
		this.sourceHost = sourceHost;
	}

	/** {@return the log level} */
	public LogLevel getLogLevel() {
		return logLevel;
	}

	/**
	 * Sets the log level.
	 *
	 * @param logLevel new log level
	 */
	public void setLogLevel(LogLevel logLevel) {
		this.logLevel = logLevel;
	}

	/** {@return the date} */
	@JsonIgnore
	public Date getDate() {
		return date;
	}

	/**
	 * Sets the date.
	 *
	 * @param date new date
	 */
	public void setDate(Date date) {
		this.date = date;
	}

	/** {@return the timestamp in epoch milliseconds} */
	public long getTimeStamp() {
		return timeStamp;
	}

	/**
	 * Sets the timestamp in epoch milliseconds.
	 *
	 * @param timeStamp timestamp in epoch milliseconds
	 */
	public void setTimeStamp(long timeStamp) {
		this.timeStamp = timeStamp;
	}

	/** {@return the identifier used to correlate related records} */
	public String getTrackingId() {
		return trackingId;
	}

	/**
	 * Sets the identifier used to correlate related records.
	 *
	 * @param trackingId identifier used to correlate related records
	 */
	public void setTrackingId(String trackingId) {
		this.trackingId = trackingId;
	}

	/** {@return the W3C Trace Context header associated with this log, or null} */
	public String getTraceparent() {
		return traceparent;
	}

	/**
	 * Associates this log with the caller's existing trace context. Set it before passing the
	 * log to {@link Logger#log(Log)}. Unsupported versions and invalid identifiers clear the value.
	 * @param traceparent the W3C Trace Context header, or null to clear it
	 */
	public void setTraceparent(String traceparent) {
		this.traceparent = TraceContext.normalize(traceparent);
	}

	/** {@return the method name} */
	public String getMethodName() {
		return methodName;
	}

	/**
	 * Sets the method name.
	 *
	 * @param methodName new method name
	 */
	public void setMethodName(String methodName) {
		this.methodName = methodName;
	}

	/** {@return the line number} */
	public int getLineNumber() {
		return lineNumber;
	}

	/**
	 * Sets the line number.
	 *
	 * @param lineNumber new line number
	 */
	public void setLineNumber(int lineNumber) {
		this.lineNumber = lineNumber;
	}

	/** {@return the module name} */
	public String getModuleName() {
		return moduleName;
	}

	/**
	 * Sets the module name.
	 *
	 * @param moduleName new module name
	 */
	public void setModuleName(String moduleName) {
		this.moduleName = moduleName;
	}

	/** {@return the class loader name} */
	public String getClassLoaderName() {
		return classLoaderName;
	}

	/**
	 * Sets the class loader name.
	 *
	 * @param classLoaderName new class loader name
	 */
	public void setClassLoaderName(String classLoaderName) {
		this.classLoaderName = classLoaderName;
	}

	/** {@return the file name} */
	public String getFileName() {
		return fileName;
	}

	/**
	 * Sets the file name.
	 *
	 * @param fileName new file name
	 */
	public void setFileName(String fileName) {
		this.fileName = fileName;
	}

	/** {@return the hash} */
	public String getHash() {
		return hash;
	}

	/**
	 * Sets the hash.
	 *
	 * @param hash new hash
	 */
	public void setHash(String hash) {
		this.hash = hash;
	}

	/** {@return whether system is set} */
	public boolean isSystem() {
		return system;
	}

	/**
	 * Sets the system.
	 *
	 * @param system new system
	 */
	public void setSystem(boolean system) {
		this.system = system;
	}

	@Override
	public Instant getInstant() {
		return super.getInstant();
	}

	@Override
	public String toString() {
		ZonedDateTime now = Instant.now().atZone(ZoneOffset.systemDefault());
		StringBuilder builder = new StringBuilder();

		builder.append("[").append(now.format(mDateFormat) ).append(" ").append(now.getHour()).append(":").append(StringUtils.leftPad(String.valueOf(now.getMinute()), 2, "0")).append(":")
				.append(StringUtils.leftPad(String.valueOf(now.getSecond()), 2, "0")).append(":")
				.append(StringUtils.leftPad(String.valueOf(now.getLong(ChronoField.MILLI_OF_SECOND)), 3, "0")).append("]");

		builder.append(" [" + logLevel + "] -> ");

		if (trackingId != null && !trackingId.isBlank()) {
			builder.append(" TRACKING ID :  ").append(trackingId).append(" - ");
		}

		builder.append(getMessage());
		return builder.toString();
	}

	/** {@return the to detail string result} */
	public String toDetailString() {
		StringBuilder builder = new StringBuilder();
		builder.append(this);
		builder.append(" | on -> [ ");
		builder.append(getSourceClassName());
		builder.append("::");
		builder.append(getMethodName());
		builder.append(":");
		builder.append(getLineNumber());
		builder.append("]");
		return builder.toString();
	}

}
