package com.approok.core.log;

import com.approok.core.async.Future;
import com.approok.core.log.audit.AuditLog;
import com.approok.core.type.LogLevel;
import com.approok.core.utils.ANSI;

import java.text.SimpleDateFormat;

/**
 * Receives log records from the runtime and sends them to a destination. Implement
 * {@link #writeLog(Log)} and the configuration methods to add a sink. Report write outcomes
 * through the returned future.
 *
 * @author muharrem ugurelli
 */
public interface LogOutputProvider {

    /** Simple date format. */
    SimpleDateFormat SIMPLE_DATE_FORMAT = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSSS z");
    /** Simple date format unified. */
    SimpleDateFormat SIMPLE_DATE_FORMAT_UNIFIED = new SimpleDateFormat("yyyyMMdd-HH-mm-ss");

    /**
     * Writes or submits one record to the sink.
     * @param log record to emit
     * @return the provider's write outcome
     */
    Future<Void> writeLog(Log log);

    /**
     * Returns the settings consulted by this log output provider.
     *
     * @return provider configuration
     */
    LogOutputConfig config();

    /**
     * Selects the output configuration. Use the configuration type expected by the concrete provider.
     *
     * @param config settings for this provider
     * @return this provider
     */
    LogOutputProvider config(LogOutputConfig config);

    /**
     * Checks the provider's level filter for a record. Audit records qualify independently of the filter.
     *
     * @param log record to evaluate
     * @return whether the record qualifies for output
     */
    default boolean canBeWritten(Log log) {
        return log instanceof AuditLog ||
                (config().getLogLevels().contains(log.getLogLevel()) ||
                        (System.getenv("wiDebug")!=null &&( log.getLogLevel() != LogLevel.DEBUG || System.getenv("wiDebug").equalsIgnoreCase("true"))));
    }

    /**
     * Writes a console representation if console output is enabled for the provider or this is the console provider.
     *
     * @param log record to format
     */
    default void printConsole(Log log) {

        if ((this instanceof ConsoleLogOutputProvider) || config().consolePrintEnabled()) {

            String color;
            switch (log.getLogLevel()) {
                case ERROR:
                    color = ANSI.ANSI_BRIGHT_RED;
                    break;
                case INFO:
                    color = ANSI.ANSI_BRIGHT_BLUE;
                    break;
                case TRACE:
                    color = ANSI.ANSI_BRIGHT_PURPLE;
                    break;
                case WARNING:
                    color = ANSI.ANSI_BRIGHT_YELLOW;
                    break;
                case DEBUG:
                    color = ANSI.ANSI_BG_RED;
                    break;
                default:
                    color = ANSI.ANSI_WHITE;
                    break;
            }
            
            System.out.println(color + log + ANSI.ANSI_RESET);
        }
    }
}
