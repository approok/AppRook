package com.approok.core.log;


import com.approok.core.type.AuditType;
import com.approok.core.type.LogLevel;

import java.util.List;

/**
 * Builds log records and dispatches them through configured output providers. Attach
 * providers to this logger for ordinary records, and configure its audit logger for
 * structured audit events.
 * @author muharrem ugurelli
 */
public interface Logger {

    /** {@return a logger and a separate audit logger, both initially without providers} */
    static Logger create() {
        return new LoggerImpl().auditLogger(new LoggerImpl());
    }

    /**
     * Sets the logger used for structured audit events.
     *
     * @param auditLogger logger for audit records
     * @return this logger
     */
    Logger auditLogger(Logger auditLogger);

    /**
     * Returns the logger used for structured audit events.
     *
     * @return configured audit logger
     */
    Logger auditLogger();

    /**
     * Appends an output provider to the list consulted when logging.
     * @param logOutputProvider sink to use
     * @return this logger
     */
    default Logger addLogOutputProvider(LogOutputProvider logOutputProvider) {
        logOutputProviders().add(logOutputProvider);
        return this;
    }

    /**
     * Add a {@link ConsoleLogOutputProvider}
     *
     * @return for fluently coding
     */
    default Logger addConsoleOutputProvider() {
        addLogOutputProvider(ConsoleLogOutputProvider.defaultConsoleLogOutputProvider());
        return this;
    }

    /**
     * Removes a provider from the dispatch list.
     * @param logOutputProvider sink to remove
     * @return this logger
     */
    default Logger removeLogOutputProvider(LogOutputProvider logOutputProvider) {
        logOutputProviders().remove(logOutputProvider);
        return this;
    }

    /**
     * To create a log with the given log
     *
     * @param log log for this operation
     * @return the log result
     */
    Log log(Log log);

    /**
     * To create a {@link LogLevel#WARNING} log by the given message
     *
     * @param message message text
     * @return the warn result
     */
    Log warn(String message);

    /**
     * To create a {@link LogLevel#ERROR} log by the given {@link Throwable}
     *
     * @param cause underlying failure
     * @return the error result
     */
    Log error(Throwable cause);

    /**
     * Same as the {@link #error(Throwable)} but with String message
     *
     * @param message message text
     * @return the error result
     */
    Log error(String message);

    /**
     * To create a {@link LogLevel#INFO} log by the given message
     *
     * @param message message text
     * @return the info result
     */
    Log info(String message);

    /**
     * To create a traceable log with a tracking number by the given
     * {@link Throwable} and {@link LogLevel}
     *
     * @param trackingId identifier used to correlate related records
     * @param cause underlying failure
     * @param logLevel log level for this operation
     * @return the trace result
     */
    Log trace(String trackingId, Throwable cause, LogLevel logLevel);

    /**
     * Same as the {@link #trace(String, Throwable, LogLevel)} but with string
     * message
     *
     * @param trackingId identifier used to correlate related records
     * @param message message text
     * @param logLevel log level for this operation
     * @return the trace result
     */
    Log trace(String trackingId, String message, LogLevel logLevel);

    /**
     * To create a traceable log when running on DEBUG mode with a tracking number
     * by the given {@link Throwable} and {@link LogLevel}
     *
     * @param trackingId identifier used to correlate related records
     * @param cause underlying failure
     * @param logLevel log level for this operation
     * @return the debug result
     */
    Log debug(String trackingId, Throwable cause, LogLevel logLevel);

    /**
     * Same as the {@link #debug(String, Throwable, LogLevel)} but with string
     * message
     *
     * @param trackingId identifier used to correlate related records
     * @param message message text
     * @param logLevel log level for this operation
     * @return the debug result
     */
    Log debug(String trackingId, String message, LogLevel logLevel);

    /**
     * Same as the {@link #debug(String, Throwable, LogLevel)} but log level is
     * {@link LogLevel#DEBUG}
     *
     * @param trackingId identifier used to correlate related records
     * @param cause underlying failure
     * @return the debug result
     */
    Log debug(String trackingId, Throwable cause);

    /**
     * Same as the {@link #debug(String, Throwable)} but with string message
     *
     * @param trackingId identifier used to correlate related records
     * @param message message text
     * @return the debug result
     */
    Log debug(String trackingId, String message);

    /**
     * To create a log when running on DEBUG mode by the given {@link Throwable} and
     * {@link LogLevel}
     *
     * @param cause underlying failure
     * @param logLevel log level for this operation
     * @return the debug result
     */
    Log debug(Throwable cause, LogLevel logLevel);

    /**
     * Same as the {@link #debug(Throwable, LogLevel)} but with string message
     *
     * @param message message text
     * @param logLevel log level for this operation
     * @return the debug result
     */
    Log debug(String message, LogLevel logLevel);

    /**
     * Same as the {@link #debug(Throwable)} but log level is
     * {@link LogLevel#DEBUG}
     *
     * @param cause underlying failure
     * @return the debug result
     */
    Log debug(Throwable cause);

    /**
     * Same as the {@link #debug(Throwable)} but with string message
     *
     * @param message message text
     * @return the debug result
     */
    Log debug(String message);

    /**
     * Builds an audit record and sends it through the audit logger.
     * @param trackingId identifier correlating related log records
     * @param auditType event that supplies text and structured fields
     * @return the audit record
     */
    Log audit(String trackingId, AuditType auditType);

    /**
     * Returns the output providers used for ordinary log records.
     *
     * @return live provider list
     */
    List<LogOutputProvider> logOutputProviders();

    /**
     * Replaces the list used to dispatch ordinary log records.
     *
     * @param logOutputProviders replacement providers
     */
    void logOutputProviders(List<LogOutputProvider> logOutputProviders);

    /** {@return the process log} */
    ProcessLog getProcessLog();

    /**
     * Sets the process log.
     *
     * @param processLog new process log
     */
    void setProcessLog(ProcessLog processLog);

    /**
     * Creates progress logging state for an operation with a known total.
     *
     * @param message text describing the operation
     * @param length total number of work units
     * @return progress log for the operation
     */
    ProcessLog createProcess(String message, int length);

}
